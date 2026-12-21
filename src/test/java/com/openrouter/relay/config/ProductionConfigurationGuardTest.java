package com.openrouter.relay.config;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ProductionConfigurationGuardTest {

    @Test
    void acceptsCompleteProductionConfiguration() {
        ProductionConfigurationGuard guard = new ProductionConfigurationGuard(validProperties(), "db-secret");

        assertThatCode(guard::validate).doesNotThrowAnyException();
    }

    @Test
    void rejectsMissingUpstreamKey() {
        RelayProperties properties = validProperties();
        properties.getUpstream().setApiKey("");

        assertThatThrownBy(() -> new ProductionConfigurationGuard(properties, "db-secret").validate())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("OPENROUTER_API_KEY");
    }

    @Test
    void rejectsAnonymousLoopbackAndDisabledArchive() {
        RelayProperties loopback = validProperties();
        loopback.getCompat().setAnonymousLoopback(true);
        assertThatThrownBy(() -> new ProductionConfigurationGuard(loopback, "db-secret").validate())
                .hasMessageContaining("RELAY_COMPAT_ANONYMOUS_LOOPBACK=false");

        RelayProperties archive = validProperties();
        archive.getGovernance().getArchive().setMode("none");
        assertThatThrownBy(() -> new ProductionConfigurationGuard(archive, "db-secret").validate())
                .hasMessageContaining("RELAY_GOVERNANCE_ARCHIVE_MODE");
    }

    @Test
    void rejectsIncompleteS3ArchiveConfiguration() {
        RelayProperties properties = validProperties();
        properties.getGovernance().getArchive().setMode("s3");
        properties.getGovernance().getArchive().setS3Endpoint("https://s3.example.test");
        properties.getGovernance().getArchive().setS3Bucket("relay-archive");
        properties.getGovernance().getArchive().setS3AccessKey("");
        properties.getGovernance().getArchive().setS3SecretKey("secret");

        assertThatThrownBy(() -> new ProductionConfigurationGuard(properties, "db-secret").validate())
                .hasMessageContaining("GOVERNANCE_S3_ACCESS_KEY");
    }

    private RelayProperties validProperties() {
        RelayProperties properties = new RelayProperties();
        properties.getUpstream().setApiKey("sk-or-v1-real-key");
        properties.getAuth().setAdminUsername("relay-admin");
        properties.getCompat().setAnonymousLoopback(false);
        properties.getGovernance().getArchive().setMode("local");
        return properties;
    }
}
