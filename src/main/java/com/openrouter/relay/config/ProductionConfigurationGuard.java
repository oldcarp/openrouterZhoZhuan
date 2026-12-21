package com.openrouter.relay.config;

import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.util.Locale;

/**
 * 生产 PostgreSQL 配置入口保护。缺少真实上游密钥、管理员、归档目标或仍启用
 * 不安全的匿名回环时直接拒绝启动，避免带病上线后才在请求阶段暴露 401/归档缺失。
 */
@Component
@Profile("postgres")
public class ProductionConfigurationGuard {

    private final RelayProperties properties;
    private final String datasourcePassword;

    public ProductionConfigurationGuard(RelayProperties properties,
                                        @Value("${spring.datasource.password:}") String datasourcePassword) {
        this.properties = properties;
        this.datasourcePassword = datasourcePassword;
    }

    @PostConstruct
    public void validate() {
        requireSecret("OPENROUTER_API_KEY", properties.getUpstream().getApiKey());
        String adminUsername = properties.getAuth().getAdminUsername();
        if (isBlank(adminUsername) || isPlaceholder(adminUsername)) {
            fail("RELAY_ADMIN_USERNAME 未配置为有效值");
        }
        requireSecret("spring.datasource.password", datasourcePassword);
        if (properties.getCompat().isAnonymousLoopback()) {
            fail("生产环境必须设置 RELAY_COMPAT_ANONYMOUS_LOOPBACK=false");
        }
        validateArchive(properties.getGovernance().getArchive());
    }

    private void validateArchive(RelayProperties.Governance.Archive archive) {
        String mode = archive.getMode() == null ? "" : archive.getMode().trim().toLowerCase(Locale.ROOT);
        if ("none".equals(mode) || mode.isBlank()) {
            fail("RELAY_GOVERNANCE_ARCHIVE_MODE 不能为 none，必须配置 local 或 s3");
        }
        if ("local".equals(mode)) {
            if (isBlank(archive.getLocalDirectory())) {
                fail("RELAY_GOVERNANCE_ARCHIVE_LOCAL_DIRECTORY 不能为空");
            }
            return;
        }
        if (!"s3".equals(mode)) {
            fail("不支持的归档模式: " + mode);
        }
        requireConfigured("RELAY_GOVERNANCE_ARCHIVE_S3_ENDPOINT", archive.getS3Endpoint());
        requireConfigured("RELAY_GOVERNANCE_ARCHIVE_S3_BUCKET", archive.getS3Bucket());
        requireSecret("GOVERNANCE_S3_ACCESS_KEY", archive.getS3AccessKey());
        requireSecret("GOVERNANCE_S3_SECRET_KEY", archive.getS3SecretKey());
    }

    private void requireSecret(String name, String value) {
        if (isBlank(value) || isPlaceholder(value)) {
            fail(name + " 未配置为有效值");
        }
    }

    private void requireConfigured(String name, String value) {
        if (isBlank(value) || isPlaceholder(value)) {
            fail(name + " 未配置为有效值");
        }
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private boolean isPlaceholder(String value) {
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        return normalized.startsWith("replace-with")
                || normalized.startsWith("your-")
                || normalized.startsWith("example")
                || normalized.contains("change-me")
                || normalized.contains("changeme");
    }

    private void fail(String message) {
        throw new IllegalStateException("生产配置校验失败: " + message);
    }
}
