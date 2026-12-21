package com.openrouter.relay.governance;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.openrouter.relay.config.RelayProperties;
import com.openrouter.relay.exception.ApiException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

@Slf4j
@Service
public class GovernanceArchiveObjectService {

    private static final int MAX_LIST_SIZE = 100;
    private static final int MAX_ERROR_LENGTH = 512;
    private static final String STATUS_UNVERIFIED = "UNVERIFIED";
    private static final String STATUS_VERIFIED = "VERIFIED";
    private static final String STATUS_MISSING = "MISSING";
    private static final String STATUS_CORRUPTED = "CORRUPTED";
    private static final String STATUS_FAILED = "FAILED";

    private final GovernanceArchiveObjectRepository repository;
    private final GovernanceSnapshotArchiveService archiveService;
    private final ObjectMapper objectMapper;
    private final RelayProperties properties;
    private final Clock clock;

    @Autowired
    public GovernanceArchiveObjectService(GovernanceArchiveObjectRepository repository,
                                          GovernanceSnapshotArchiveService archiveService,
                                          ObjectMapper objectMapper,
                                          RelayProperties properties) {
        this(repository, archiveService, objectMapper, properties, Clock.systemDefaultZone());
    }

    GovernanceArchiveObjectService(GovernanceArchiveObjectRepository repository,
                                   GovernanceSnapshotArchiveService archiveService,
                                   ObjectMapper objectMapper,
                                   RelayProperties properties,
                                   Clock clock) {
        this.repository = repository;
        this.archiveService = archiveService;
        this.objectMapper = objectMapper;
        this.properties = properties;
        this.clock = clock == null ? Clock.systemDefaultZone() : clock;
    }

    @Transactional
    public Optional<GovernanceArchiveObjectEntity> recordArchived(GovernanceReportSnapshotEntity snapshot,
                                                                   String payloadJson,
                                                                   GovernanceSnapshotArchiveResult result) {
        if (snapshot == null || snapshot.getId() == null || result == null || !result.archived()) {
            return Optional.empty();
        }
        String target = normalizeTarget(result.target());
        if (!"LOCAL".equals(target) && !"S3".equals(target)) {
            return Optional.empty();
        }
        String location = result.location();
        if (location == null || location.isBlank()) {
            return Optional.empty();
        }
        byte[] payloadBytes = payloadJson == null
                ? new byte[0] : payloadJson.getBytes(StandardCharsets.UTF_8);
        String checksum = result.checksumSha256() == null || result.checksumSha256().isBlank()
                ? sha256(payloadBytes) : result.checksumSha256();
        long size = result.sizeBytes() > 0L ? result.sizeBytes() : payloadBytes.length;
        String objectKey = result.objectKey() == null || result.objectKey().isBlank()
                ? fallbackObjectKey(target, location) : result.objectKey();
        String id = deterministicId(snapshot.getId(), target, location);
        LocalDateTime now = LocalDateTime.now(clock);
        Optional<GovernanceArchiveObjectEntity> existing = repository.findById(id);
        GovernanceArchiveObjectEntity entity = existing.orElseGet(GovernanceArchiveObjectEntity::new);
        boolean checksumChanged = existing.isPresent()
                && !checksum.equals(entity.getChecksumSha256());
        if (existing.isEmpty()) {
            entity.setId(id);
            entity.setSnapshotId(snapshot.getId());
            entity.setCreatedAt(now);
            entity.setArchivedAt(now);
            entity.setVerificationStatus(STATUS_UNVERIFIED);
            entity.setVerificationCount(0);
            entity.setRestoreStatus(STATUS_UNVERIFIED);
            entity.setRestoreVerificationCount(0);
        } else if (checksumChanged) {
            entity.setArchivedAt(now);
            entity.setVerificationStatus(STATUS_UNVERIFIED);
            entity.setVerificationMethod(null);
            entity.setLastVerifiedAt(null);
            entity.setLastVerificationError(null);
            entity.setRestoreStatus(STATUS_UNVERIFIED);
            entity.setLastRestoreVerifiedAt(null);
        }
        entity.setSnapshotId(snapshot.getId());
        entity.setTarget(target);
        entity.setLocation(location);
        entity.setObjectKey(objectKey);
        entity.setBucket(result.bucket());
        entity.setChecksumSha256(checksum);
        entity.setSizeBytes(Math.max(0L, size));
        applyLifecycle(entity, target, now);
        entity.setUpdatedAt(now);
        return Optional.of(repository.save(entity));
    }

    @Transactional(readOnly = true)
    public List<GovernanceArchiveObjectEntity> list(String target, String verificationStatus,
                                                     String restoreStatus, String lifecycleState,
                                                     String snapshotId, Integer requestedLimit) {
        int limit = requestedLimit == null || requestedLimit <= 0
                ? 50 : Math.min(MAX_LIST_SIZE, requestedLimit);
        List<GovernanceArchiveObjectEntity> source = snapshotId == null || snapshotId.isBlank()
                ? repository.findAllByOrderByArchivedAtDesc()
                : repository.findBySnapshotIdOrderByArchivedAtDesc(snapshotId.trim());
        String targetFilter = blankToNull(target);
        String verificationFilter = upperOrNull(verificationStatus);
        String restoreFilter = upperOrNull(restoreStatus);
        String lifecycleFilter = upperOrNull(lifecycleState);
        LocalDateTime now = LocalDateTime.now(clock);
        List<GovernanceArchiveObjectEntity> result = new ArrayList<>();
        for (GovernanceArchiveObjectEntity entity : source) {
            if (targetFilter != null && !targetFilter.equalsIgnoreCase(entity.getTarget())) {
                continue;
            }
            if (verificationFilter != null
                    && !verificationFilter.equalsIgnoreCase(entity.getVerificationStatus())) {
                continue;
            }
            if (restoreFilter != null && !restoreFilter.equalsIgnoreCase(entity.getRestoreStatus())) {
                continue;
            }
            if (lifecycleFilter != null
                    && !lifecycleFilter.equalsIgnoreCase(lifecycleState(entity, now))) {
                continue;
            }
            result.add(entity);
            if (result.size() >= limit) {
                break;
            }
        }
        return result;
    }

    @Transactional(readOnly = true)
    public GovernanceArchiveObjectEntity get(String id) {
        if (id == null || id.isBlank()) {
            throw ApiException.badRequest("归档对象 ID 不能为空");
        }
        return repository.findById(id.trim())
                .orElseThrow(() -> ApiException.notFound("归档对象不存在"));
    }

    @Transactional(readOnly = true)
    public GovernanceArchiveObjectStats stats() {
        LocalDateTime now = LocalDateTime.now(clock);
        long totalSize = 0L;
        long failures = 0L;
        long due = 0L;
        Map<String, Long> byTarget = new LinkedHashMap<>();
        Map<String, Long> byVerification = new LinkedHashMap<>();
        Map<String, Long> byRestore = new LinkedHashMap<>();
        Map<String, Long> byLifecycle = new LinkedHashMap<>();
        List<GovernanceArchiveObjectEntity> all = repository.findAll();
        for (GovernanceArchiveObjectEntity entity : all) {
            totalSize += Math.max(0L, entity.getSizeBytes());
            increment(byTarget, entity.getTarget());
            increment(byVerification, entity.getVerificationStatus());
            increment(byRestore, entity.getRestoreStatus());
            String lifecycle = lifecycleState(entity, now);
            increment(byLifecycle, lifecycle);
            if (isFailure(entity.getVerificationStatus())) {
                failures++;
            }
            if ("EXPIRED".equals(lifecycle)) {
                due++;
            }
        }
        return new GovernanceArchiveObjectStats(now, all.size(), totalSize,
                Map.copyOf(byTarget), Map.copyOf(byVerification), Map.copyOf(byRestore),
                Map.copyOf(byLifecycle), failures, due);
    }
    public GovernanceArchiveVerificationResult verify(String id) {
        return verifyEntity(get(id), false);
    }

    public GovernanceArchiveVerificationResult restoreVerify(String id) {
        return verifyEntity(get(id), true);
    }

    public List<GovernanceArchiveVerificationResult> verifyBatch(Integer requestedLimit) {
        RelayProperties.Governance.Archive config = properties.getGovernance().getArchive();
        int configured = Math.max(1, config.getVerificationBatchSize());
        int limit = requestedLimit == null || requestedLimit <= 0
                ? configured : Math.min(MAX_LIST_SIZE, requestedLimit);
        LinkedHashMap<String, GovernanceArchiveObjectEntity> candidates = new LinkedHashMap<>();
        for (GovernanceArchiveObjectEntity entity
                : repository.findByVerificationStatusOrderByArchivedAtAsc(STATUS_UNVERIFIED)) {
            if (candidates.size() >= limit) {
                break;
            }
            candidates.put(entity.getId(), entity);
        }
        if (candidates.size() < limit) {
            for (GovernanceArchiveObjectEntity entity : repository.findAllByOrderByLastVerifiedAtAsc()) {
                if (candidates.size() >= limit) {
                    break;
                }
                if (!STATUS_UNVERIFIED.equals(entity.getVerificationStatus())) {
                    candidates.putIfAbsent(entity.getId(), entity);
                }
            }
        }
        boolean restoreRequested = config.isRestoreVerificationEnabled();
        List<GovernanceArchiveVerificationResult> results = new ArrayList<>(candidates.size());
        for (GovernanceArchiveObjectEntity entity : candidates.values()) {
            results.add(verifyEntity(entity, restoreRequested));
        }
        return results;
    }

    private GovernanceArchiveVerificationResult verifyEntity(GovernanceArchiveObjectEntity entity,
                                                              boolean restoreRequested) {
        LocalDateTime now = LocalDateTime.now(clock);
        String previousStatus = entity.getVerificationStatus();
        String target = normalizeTarget(entity.getTarget());
        String method = "S3".equals(target) ? "S3_SHA256" : "LOCAL_SHA256";
        String status;
        String restoreStatus = entity.getRestoreStatus();
        boolean restoreVerified = false;
        String actualChecksum = null;
        long actualSize = 0L;
        boolean sizeMatches = false;
        boolean checksumMatches = false;
        String error = null;
        try {
            byte[] bytes = archiveService.readArchivedObject(entity.getTarget(), entity.getLocation(),
                    entity.getObjectKey(), entity.getBucket());
            actualSize = bytes.length;
            actualChecksum = sha256(bytes);
            sizeMatches = actualSize == entity.getSizeBytes();
            checksumMatches = actualChecksum.equalsIgnoreCase(entity.getChecksumSha256());
            if (sizeMatches && checksumMatches) {
                status = STATUS_VERIFIED;
                if (restoreRequested) {
                    if (restorable(bytes)) {
                        restoreStatus = STATUS_VERIFIED;
                        restoreVerified = true;
                    } else {
                        restoreStatus = STATUS_FAILED;
                        error = "归档对象校验通过但无法解析为治理快照";
                    }
                }
            } else {
                status = STATUS_CORRUPTED;
                List<String> mismatches = new ArrayList<>();
                if (!sizeMatches) {
                    mismatches.add("size_mismatch");
                }
                if (!checksumMatches) {
                    mismatches.add("checksum_mismatch");
                }
                error = String.join(",", mismatches);
                if (restoreRequested) {
                    restoreStatus = STATUS_FAILED;
                }
            }
        } catch (GovernanceSnapshotArchiveService.ArchiveObjectMissingException exception) {
            status = STATUS_MISSING;
            error = exception.getMessage();
            if (restoreRequested) {
                restoreStatus = STATUS_FAILED;
            }
        } catch (IOException | RuntimeException exception) {
            status = STATUS_FAILED;
            error = exception.getMessage() == null
                    ? exception.getClass().getSimpleName() : exception.getMessage();
            if (restoreRequested) {
                restoreStatus = STATUS_FAILED;
            }
        }

        entity.setVerificationStatus(status);
        entity.setVerificationMethod(method);
        entity.setLastVerifiedAt(now);
        entity.setVerificationCount(entity.getVerificationCount() + 1);
        entity.setLastVerificationError(truncate(error, MAX_ERROR_LENGTH));
        if (restoreRequested) {
            entity.setRestoreStatus(restoreStatus == null ? STATUS_FAILED : restoreStatus);
            entity.setRestoreVerificationCount(entity.getRestoreVerificationCount() + 1);
            if (restoreVerified) {
                entity.setLastRestoreVerifiedAt(now);
            }
        }
        entity.setUpdatedAt(now);
        repository.save(entity);
        return new GovernanceArchiveVerificationResult(
                entity.getId(), entity.getSnapshotId(), target, status, previousStatus,
                entity.getChecksumSha256(), actualChecksum, entity.getSizeBytes(), actualSize,
                checksumMatches, sizeMatches, restoreRequested, restoreVerified,
                entity.getRestoreStatus(), truncate(error, MAX_ERROR_LENGTH), now);
    }

    private boolean restorable(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            return false;
        }
        try {
            JsonNode root = objectMapper.readTree(bytes);
            return root != null && root.isObject()
                    && root.has("governanceReport")
                    && root.has("trendReport")
                    && root.has("hourlyCapacity");
        } catch (IOException exception) {
            return false;
        }
    }
    @Transactional(readOnly = true)
    public GovernanceArchiveLifecyclePolicy lifecyclePolicy() {
        RelayProperties.Governance.Archive config = properties.getGovernance().getArchive();
        LocalDateTime now = LocalDateTime.now(clock);
        int retentionDays = Math.max(0, config.getLifecycleRetentionDays());
        long due = 0L, active = 0L, forever = 0L;
        for (GovernanceArchiveObjectEntity entity : repository.findAll()) {
            String state = lifecycleState(entity, now);
            if ("EXPIRED".equals(state)) {
                due++;
            } else if ("FOREVER".equals(state)) {
                forever++;
            } else {
                active++;
            }
        }
        String archiveMode = config.getMode() == null || config.getMode().isBlank()
                ? "none" : config.getMode().trim().toLowerCase(Locale.ROOT);
        String prefix = normalizePrefix(config.getS3Prefix());
        String ruleId = config.getS3LifecycleRuleId() == null
                || config.getS3LifecycleRuleId().isBlank()
                ? "openrouter-relay-archive-lifecycle" : config.getS3LifecycleRuleId().trim();
        boolean s3LifecycleEnabled = "s3".equals(archiveMode) && retentionDays > 0;
        Map<String, Object> rule = new LinkedHashMap<>();
        rule.put("id", ruleId);
        rule.put("status", s3LifecycleEnabled ? "Enabled" : "Disabled");
        rule.put("filterPrefix", prefix);
        if (retentionDays > 0) {
            rule.put("expirationDays", retentionDays);
        } else {
            rule.put("expirationDays", null);
        }
        rule.put("note", "Preview only; apply this rule in the object store outside the application");
        return new GovernanceArchiveLifecyclePolicy(
                now, archiveMode, retentionDays, ruleId, config.getS3Bucket(), prefix,
                config.getLocalDirectory(), s3LifecycleEnabled, due, active, forever, rule);
    }

    public String lifecycleStateFor(GovernanceArchiveObjectEntity entity) {
        return lifecycleState(entity, LocalDateTime.now(clock));
    }

    private void applyLifecycle(GovernanceArchiveObjectEntity entity, String target, LocalDateTime now) {
        int retentionDays = Math.max(0,
                properties.getGovernance().getArchive().getLifecycleRetentionDays());
        entity.setLifecycleRetentionDays(retentionDays);
        entity.setLifecycleExpiresAt(retentionDays <= 0 ? null : now.plusDays(retentionDays));
        if ("S3".equals(target)) {
            String ruleId = properties.getGovernance().getArchive().getS3LifecycleRuleId();
            String normalized = ruleId == null || ruleId.isBlank()
                    ? "openrouter-relay-archive-lifecycle" : ruleId.trim();
            entity.setLifecyclePolicy(retentionDays <= 0
                    ? "s3-external-no-expiry" : "s3-lifecycle:" + normalized);
        } else {
            entity.setLifecyclePolicy(retentionDays <= 0
                    ? "local-forever" : "local-retain-" + retentionDays + "d");
        }
    }

    private String lifecycleState(GovernanceArchiveObjectEntity entity, LocalDateTime now) {
        if (entity.getLifecycleRetentionDays() <= 0 || entity.getLifecycleExpiresAt() == null) {
            return "FOREVER";
        }
        return now.isBefore(entity.getLifecycleExpiresAt()) ? "ACTIVE" : "EXPIRED";
    }

    private void increment(Map<String, Long> counts, String value) {
        String key = value == null || value.isBlank() ? "UNKNOWN" : value.trim().toUpperCase(Locale.ROOT);
        counts.merge(key, 1L, Long::sum);
    }

    private boolean isFailure(String status) {
        return STATUS_MISSING.equalsIgnoreCase(status)
                || STATUS_CORRUPTED.equalsIgnoreCase(status)
                || STATUS_FAILED.equalsIgnoreCase(status);
    }

    private String normalizeTarget(String value) {
        return value == null || value.isBlank() ? "UNKNOWN" : value.trim().toUpperCase(Locale.ROOT);
    }

    private String fallbackObjectKey(String target, String location) {
        if ("S3".equals(target)) {
            int marker = location.indexOf("s3://");
            if (marker >= 0) {
                String remainder = location.substring(marker + 5);
                int slash = remainder.indexOf('/');
                if (slash >= 0 && slash + 1 < remainder.length()) {
                    return remainder.substring(slash + 1);
                }
            }
        }
        int slash = Math.max(location.lastIndexOf('/'), location.lastIndexOf('\\'));
        return slash >= 0 && slash + 1 < location.length() ? location.substring(slash + 1) : location;
    }

    private String normalizePrefix(String prefix) {
        if (prefix == null || prefix.isBlank()) {
            return "";
        }
        String normalized = prefix.trim().replace('\\', '/');
        while (normalized.startsWith("/")) {
            normalized = normalized.substring(1);
        }
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized.isEmpty() ? "" : normalized + "/";
    }

    private String deterministicId(String snapshotId, String target, String location) {
        return sha256((snapshotId + "\u0000" + target + "\u0000" + location)
                .getBytes(StandardCharsets.UTF_8));
    }

    private String sha256(byte[] value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 unavailable", exception);
        }
    }

    private String truncate(String value, int maxLength) {
        if (value == null) {
            return null;
        }
        return value.length() <= maxLength ? value : value.substring(0, maxLength);
    }

    private String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private String upperOrNull(String value) {
        return value == null || value.isBlank() ? null : value.trim().toUpperCase(Locale.ROOT);
    }
}