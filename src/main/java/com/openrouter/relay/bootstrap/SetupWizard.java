package com.openrouter.relay.bootstrap;

import java.io.BufferedReader;
import java.io.Console;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Properties;

public final class SetupWizard {


    public SetupResult run(Path configPath, Prompt prompt) {
        Path absoluteConfig = configPath.toAbsolutePath().normalize();
        Properties existing = LocalConfigStore.load(absoluteConfig);

        String upstreamKey = existing.getProperty("relay.upstream.api-key", "");
        while (upstreamKey == null || upstreamKey.isBlank()) {
            String entered = prompt.readSecret("OpenRouter API Key", false);
            if (entered != null && !entered.isBlank()) {
                upstreamKey = entered.trim();
            } else if (existing.getProperty("relay.upstream.api-key", "").isBlank()) {
                prompt.println("该项为必填，请重新输入。");
            }
        }
        if (!upstreamKey.equals(existing.getProperty("relay.upstream.api-key", ""))) {
            existing.setProperty("relay.upstream.api-key", upstreamKey);
        }

        int port = promptPort(prompt, existing.getProperty("server.port", "8080"));
        String address = prompt.read("监听地址（0.0.0.0 表示局域网/公网可访问）",
                existing.getProperty("server.address", "0.0.0.0"));
        if (address.isBlank()) {
            address = "0.0.0.0";
        }
        String admin = prompt.read("管理员用户名", existing.getProperty("relay.auth.admin-username", "admin"));
        if (admin.isBlank()) {
            admin = "admin";
        }
        String defaultData = existing.getProperty("relay.storage.data-directory",
                LocalConfigStore.normalizedPath(LocalConfigStore.defaultHome().resolve("data")));
        String dataValue = prompt.read("本地数据目录", defaultData);
        Path dataDirectory = Paths.get(LocalConfigStore.expandHome(dataValue)).toAbsolutePath().normalize();
        String localToken = existing.getProperty("relay.compat.local-token", "");
        if (localToken.isBlank()) {
            localToken = LocalConfigStore.generateLocalToken();
        }
        boolean loopback = parseBoolean(prompt.read("允许本机回环 Ollama 客户端免密钥? (Y/n)",
                existing.getProperty("relay.compat.anonymous-loopback", "true")), true);

        existing.setProperty("server.port", String.valueOf(port));
        existing.setProperty("server.address", address.trim());
        existing.setProperty("server.shutdown", "graceful");
        existing.setProperty("relay.storage.data-directory", LocalConfigStore.normalizedPath(dataDirectory));
        existing.setProperty("relay.auth.admin-username", admin.trim());
        existing.setProperty("spring.datasource.url", LocalConfigStore.sqliteUrl(dataDirectory));
        existing.setProperty("relay.governance.archive.local-directory",
                LocalConfigStore.normalizedPath(dataDirectory.resolve("governance-snapshots")));
        existing.setProperty("relay.compat.local-token", localToken);
        existing.setProperty("relay.compat.local-username", "local-compat");
        existing.setProperty("relay.compat.anonymous-loopback", String.valueOf(loopback));
        existing.setProperty("relay.compat.auto-route-unknown-models", "true");

        try {
            Files.createDirectories(dataDirectory);
        } catch (IOException exception) {
            throw new IllegalStateException("无法创建本地数据目录: " + dataDirectory, exception);
        }
        LocalConfigStore.save(absoluteConfig, existing);

        String baseUrl = "http://localhost:" + port;
        prompt.println("");
        prompt.println("配置已保存到: " + absoluteConfig);
        prompt.println("本地数据目录: " + dataDirectory);
        prompt.println("本地客户端令牌（请复制到支持自定义 API Key 的客户端）:");
        prompt.println("  " + localToken);
        prompt.println("");
        prompt.println("连接地址:");
        prompt.println("  OpenAI / Responses / Legacy: " + baseUrl + "/v1");
        prompt.println("  Anthropic Messages:          " + baseUrl);
        prompt.println("  Gemini API:                  " + baseUrl + "/v1beta");
        prompt.println("  Ollama API:                  " + baseUrl);
        prompt.println("  Azure OpenAI 兼容别名:       " + baseUrl + "/openai/deployments/{model}");
        if (loopback) {
            prompt.println("  本机 Ollama 客户端可不带密钥；远端客户端仍必须提供上述令牌。");
        }
        prompt.println("以后每次启动会自动读取该配置文件；如需重新配置，请使用 --setup。");
        return new SetupResult(absoluteConfig, dataDirectory, port, address.trim(), localToken);
    }

    private int promptPort(Prompt prompt, String defaultValue) {
        for (int attempt = 0; attempt < 5; attempt++) {
            String value = prompt.read("监听端口", defaultValue);
            try {
                int port = Integer.parseInt(value == null || value.isBlank() ? defaultValue : value.trim());
                if (port >= 1 && port <= 65535) {
                    return port;
                }
            } catch (NumberFormatException ignored) {
                // 重新提示。
            }
            prompt.println("端口必须在 1 到 65535 之间。");
        }
        return 8080;
    }

    private boolean parseBoolean(String value, boolean defaultValue) {
        if (value == null || value.isBlank()) {
            return defaultValue;
        }
        String normalized = value.trim().toLowerCase();
        return normalized.equals("y") || normalized.equals("yes") || normalized.equals("true")
                || normalized.equals("1") || normalized.equals("是");
    }

    public interface Prompt {
        String read(String label, String defaultValue);

        String readSecret(String label, boolean keepExisting);

        void println(String message);
    }

    public static final class ConsolePrompt implements Prompt {
        private final Console console;

        public ConsolePrompt(Console console) {
            this.console = console;
        }

        @Override
        public String read(String label, String defaultValue) {
            String suffix = defaultValue == null || defaultValue.isBlank() ? "" : " [" + defaultValue + "]";
            String value = console.readLine("%s%s: ", label, suffix);
            return value == null || value.isBlank() ? defaultValue : value.trim();
        }

        @Override
        public String readSecret(String label, boolean keepExisting) {
            String suffix = keepExisting ? "（留空保持当前）" : "";
            char[] value = console.readPassword("%s%s: ", label, suffix);
            return value == null ? "" : new String(value).trim();
        }

        @Override
        public void println(String message) {
            console.printf("%s%n", message);
        }
    }

    public static final class StreamPrompt implements Prompt {
        private final BufferedReader reader;
        private final PrintWriter writer;

        public StreamPrompt(InputStream input, java.io.PrintStream output) {
            this.reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8));
            this.writer = new PrintWriter(output, true);
            this.output = output;
        }

        private final java.io.PrintStream output;

        @Override
        public String read(String label, String defaultValue) {
            writer.print(label + (defaultValue == null || defaultValue.isBlank() ? "" : " [" + defaultValue + "]") + ": ");
            writer.flush();
            try {
                String value = reader.readLine();
                return value == null || value.isBlank() ? defaultValue : value.trim();
            } catch (IOException exception) {
                return defaultValue;
            }
        }

        @Override
        public String readSecret(String label, boolean keepExisting) {
            writer.print(label + (keepExisting ? "（留空保持当前）" : "") + ": ");
            writer.flush();
            try {
                String value = reader.readLine();
                return value == null ? "" : value.trim();
            } catch (IOException exception) {
                return "";
            }
        }

        @Override
        public void println(String message) {
            output.println(message);
        }
    }

    public record SetupResult(Path configPath, Path dataDirectory, int port,
                              String bindAddress, String localToken) {
    }
}