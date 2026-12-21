package com.openrouter.relay.bootstrap;

import java.io.IOException;
import java.io.OutputStream;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.Properties;
import java.util.Set;

public final class LocalConfigStore {

    public static final String HOME_ENV = "OPENROUTER_RELAY_HOME";
    public static final String CONFIG_ENV = "OPENROUTER_RELAY_CONFIG";
    public static final String CONFIG_FILE = "config.properties";
    private static final SecureRandom RANDOM = new SecureRandom();

    private LocalConfigStore() {
    }

    public static Path defaultHome() {
        String override = System.getenv(HOME_ENV);
        if (override != null && !override.isBlank()) {
            return Paths.get(expandHome(override.trim())).toAbsolutePath().normalize();
        }
        return Paths.get(System.getProperty("user.home"), ".openrouter-relay")
                .toAbsolutePath().normalize();
    }

    public static Path defaultConfigPath() {
        String override = System.getenv(CONFIG_ENV);
        if (override != null && !override.isBlank()) {
            return Paths.get(expandHome(override.trim())).toAbsolutePath().normalize();
        }
        return defaultHome().resolve(CONFIG_FILE);
    }

    public static String expandHome(String value) {
        if (value == null) {
            return null;
        }
        if ("~".equals(value)) {
            return System.getProperty("user.home");
        }
        if (value.startsWith("~/") || value.startsWith("~\\")) {
            return Paths.get(System.getProperty("user.home"), value.substring(2)).toString();
        }
        return value;
    }

    public static Properties load(Path configPath) {
        Properties properties = new Properties();
        if (configPath == null || !Files.exists(configPath)) {
            return properties;
        }
        try (Reader reader = Files.newBufferedReader(configPath, StandardCharsets.UTF_8)) {
            properties.load(reader);
        } catch (IOException exception) {
            throw new IllegalStateException("无法读取配置文件: " + configPath, exception);
        }
        return properties;
    }

    public static void save(Path configPath, Properties properties) {
        try {
            Path absolute = configPath.toAbsolutePath().normalize();
            if (absolute.getParent() != null) {
                Files.createDirectories(absolute.getParent());
            }
            Path temp = absolute.resolveSibling(absolute.getFileName() + ".tmp");
            try (OutputStream output = Files.newOutputStream(temp)) {
                properties.store(output,
                        "OpenRouter Relay local configuration - keep this file private");
            }
            try {
                Files.move(temp, absolute, StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException exception) {
                Files.move(temp, absolute, StandardCopyOption.REPLACE_EXISTING);
            }
            securePermissions(absolute);
        } catch (IOException exception) {
            throw new IllegalStateException("无法保存配置文件: " + configPath, exception);
        }
    }

    public static String generateLocalToken() {
        byte[] bytes = new byte[24];
        RANDOM.nextBytes(bytes);
        return "ork_" + HexFormat.of().formatHex(bytes);
    }

    public static String sqliteUrl(Path dataDirectory) {
        String file = dataDirectory.resolve("relay.db").toAbsolutePath().normalize()
                .toString().replace('\\', '/');
        return "jdbc:sqlite:" + file + "?journal_mode=WAL&busy_timeout=5000";
    }

    public static String normalizedPath(Path path) {
        return path.toAbsolutePath().normalize().toString().replace('\\', '/');
    }

    private static void securePermissions(Path path) {
        try {
            if (Files.getFileStore(path).supportsFileAttributeView("posix")) {
                Files.setPosixFilePermissions(path, Set.of(
                        PosixFilePermission.OWNER_READ,
                        PosixFilePermission.OWNER_WRITE));
            }
        } catch (IOException | UnsupportedOperationException ignored) {
            // Windows 或只读/受限文件系统不支持 POSIX 权限，保留平台默认权限。
        }
    }
}