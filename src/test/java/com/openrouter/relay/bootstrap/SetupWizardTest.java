package com.openrouter.relay.bootstrap;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;

class SetupWizardTest {

    @TempDir
    Path tempDir;

    @Test
    void collectsInitialSettingsCreatesDataDirectoryAndWritesPrivateConfig() {
        Path config = tempDir.resolve("home").resolve("config.properties");
        Path data = tempDir.resolve("local-data");
        QueuePrompt prompt = new QueuePrompt("sk-or-test",
                "9090", "127.0.0.1", "boss", data.toString(), "n");

        SetupWizard.SetupResult result = new SetupWizard().run(config, prompt);

        Properties properties = LocalConfigStore.load(config);
        assertThat(result.configPath()).isEqualTo(config.toAbsolutePath().normalize());
        assertThat(result.port()).isEqualTo(9090);
        assertThat(result.localToken()).startsWith("ork_");
        assertThat(Files.isDirectory(data)).isTrue();
        assertThat(properties.getProperty("relay.upstream.api-key")).isEqualTo("sk-or-test");
        assertThat(properties.getProperty("server.port")).isEqualTo("9090");
        assertThat(properties.getProperty("server.address")).isEqualTo("127.0.0.1");
        assertThat(properties.getProperty("relay.auth.admin-username")).isEqualTo("boss");
        assertThat(properties.getProperty("spring.datasource.url"))
                .contains("relay.db").contains("journal_mode=WAL");
        assertThat(properties.getProperty("relay.governance.archive.local-directory"))
                .contains("governance-snapshots");
        assertThat(properties.getProperty("relay.compat.local-token")).isEqualTo(result.localToken());
        assertThat(properties.getProperty("relay.compat.anonymous-loopback")).isEqualTo("false");
        assertThat(prompt.printed).anyMatch(line -> line.contains(result.localToken()));
        assertThat(prompt.printed).anyMatch(line -> line.contains("Anthropic Messages"));
        assertThat(prompt.printed).noneMatch(line -> line.contains("sk-or-test"));
    }

    @Test
    void preservesExistingKeyAndLocalTokenDuringReconfiguration() {
        Path config = tempDir.resolve("config.properties");
        Properties existing = new Properties();
        existing.setProperty("relay.upstream.api-key", "sk-existing");
        existing.setProperty("relay.compat.local-token", "ork_existing");
        existing.setProperty("relay.storage.data-directory", tempDir.resolve("old-data").toString());
        LocalConfigStore.save(config, existing);
        Path newData = tempDir.resolve("new-data");
        QueuePrompt prompt = new QueuePrompt("9191", "0.0.0.0", "root", newData.toString(), "y");

        SetupWizard.SetupResult result = new SetupWizard().run(config, prompt);

        Properties updated = LocalConfigStore.load(config);
        assertThat(prompt.secretRequests).isZero();
        assertThat(updated.getProperty("relay.upstream.api-key")).isEqualTo("sk-existing");
        assertThat(updated.getProperty("relay.compat.local-token")).isEqualTo("ork_existing");
        assertThat(result.localToken()).isEqualTo("ork_existing");
        assertThat(updated.getProperty("server.port")).isEqualTo("9191");
        assertThat(updated.getProperty("relay.compat.anonymous-loopback")).isEqualTo("true");
    }

    private static final class QueuePrompt implements SetupWizard.Prompt {
        private final Deque<String> answers = new ArrayDeque<>();
        private final List<String> printed = new ArrayList<>();
        private int secretRequests;

        private QueuePrompt(String... answers) {
            for (String answer : answers) {
                this.answers.add(answer);
            }
        }

        @Override
        public String read(String label, String defaultValue) {
            return answers.isEmpty() ? defaultValue : answers.removeFirst();
        }

        @Override
        public String readSecret(String label, boolean keepExisting) {
            secretRequests++;
            return answers.isEmpty() ? "" : answers.removeFirst();
        }

        @Override
        public void println(String message) {
            printed.add(message);
        }
    }
}
