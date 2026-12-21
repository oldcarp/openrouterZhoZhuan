package com.openrouter.relay.bootstrap;

import com.openrouter.relay.config.RelayProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.web.context.WebServerApplicationContext;
import org.springframework.context.ApplicationContext;
import org.springframework.stereotype.Component;

import java.nio.file.Files;
import java.nio.file.Path;

@Slf4j
@Component
@RequiredArgsConstructor
public class LocalStartupReporter implements ApplicationRunner {

    private final RelayProperties properties;
    private final ApplicationContext applicationContext;

    @Value("${local.server.port:${server.port:8080}}")
    private int port;

    @Value("${server.address:0.0.0.0}")
    private String bindAddress;

    @Override
    public void run(ApplicationArguments args) {
        Path config = LocalConfigStore.defaultConfigPath();
        if (!Files.isRegularFile(config) && (properties.getCompat().getLocalToken() == null
                || properties.getCompat().getLocalToken().isBlank())) {
            return;
        }
        String displayHost = "0.0.0.0".equals(bindAddress) || "::".equals(bindAddress)
                ? "localhost" : bindAddress;
        int resolvedPort = port;
        if (applicationContext instanceof WebServerApplicationContext webContext
                && webContext.getWebServer() != null) {
            resolvedPort = webContext.getWebServer().getPort();
        }
        String base = "http://" + displayHost + ":" + resolvedPort;
        log.info("OpenRouter Relay 已启动：配置={}，数据目录={}",
                config, properties.getStorage().getDataDirectory());
        log.info("兼容入口：OpenAI {}/v1 · Anthropic {}/v1/messages · Gemini {}/v1beta · Ollama {}/api",
                base, base, base, base);
        log.info("本地客户端令牌已加载（不在此处输出，配置文件位于 {}）", config);
    }
}