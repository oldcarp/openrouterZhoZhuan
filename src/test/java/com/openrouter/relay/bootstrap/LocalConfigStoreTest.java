package com.openrouter.relay.bootstrap;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;

class LocalConfigStoreTest {

    @TempDir
    Path tempDir;

    @Test
    void savesAndLoadsPropertiesAtomicallyInUtf8() {
        Path config = tempDir.resolve("home").resolve("config.properties");
        Properties properties = new Properties();
        properties.setProperty("relay.upstream.api-key", "sk-test");
        properties.setProperty("relay.storage.data-directory", tempDir.resolve("数据").toString());

        LocalConfigStore.save(config, properties);
        Properties loaded = LocalConfigStore.load(config);

        assertThat(Files.isRegularFile(config)).isTrue();
        assertThat(loaded.getProperty("relay.upstream.api-key")).isEqualTo("sk-test");
        assertThat(loaded.getProperty("relay.storage.data-directory")).contains("数据");
    }

    @Test
    void generatesStableFormatTokenAndSqliteUrl() {
        String token = LocalConfigStore.generateLocalToken();

        assertThat(token).startsWith("ork_").hasSize(52);
        assertThat(LocalConfigStore.generateLocalToken()).isNotEqualTo(token);
        String url = LocalConfigStore.sqliteUrl(tempDir.resolve("data"));
        assertThat(url).startsWith("jdbc:sqlite:").contains("/data/relay.db?")
                .contains("journal_mode=WAL").contains("busy_timeout=5000");
    }
}
