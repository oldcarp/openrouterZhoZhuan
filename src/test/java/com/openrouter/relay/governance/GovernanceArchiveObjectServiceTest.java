package com.openrouter.relay.governance;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.openrouter.relay.config.RelayProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class GovernanceArchiveObjectServiceTest {

    private final GovernanceArchiveObjectRepository repository =
            mock(GovernanceArchiveObjectRepository.class);
    private final GovernanceSnapshotArchiveService archiveService =
            mock(GovernanceSnapshotArchiveService.class);
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final RelayProperties properties = new RelayProperties();
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-21T02:00:00Z"), ZoneOffset.UTC);
    private final Map<String, GovernanceArchiveObjectEntity> stored = new LinkedHashMap<>();
    private GovernanceArchiveObjectService service;

    @BeforeEach
    void setUp() {
        when(repository.save(any())).thenAnswer(invocation -> {
            GovernanceArchiveObjectEntity entity = invocation.getArgument(0);
            stored.put(entity.getId(), entity);
            return entity;
        });
        when(repository.findById(anyString())).thenAnswer(invocation ->
                Optional.ofNullable(stored.get(invocation.getArgument(0))));
        when(repository.findAll()).thenAnswer(invocation -> new ArrayList<>(stored.values()));
        when(repository.findAllByOrderByArchivedAtDesc()).thenAnswer(invocation ->
                new ArrayList<>(stored.values()));
        when(repository.findBySnapshotIdOrderByArchivedAtDesc(anyString())).thenAnswer(invocation ->
                stored.values().stream()
                        .filter(item -> invocation.getArgument(0).equals(item.getSnapshotId()))
                        .toList());
        service = new GovernanceArchiveObjectService(repository, archiveService,
                objectMapper, properties, clock);
    }

    @Test
    void indexesArchivedObjectWithChecksumLifecycleAndPreservesRetryVerification() {
        properties.getGovernance().getArchive().setMode("local");
        properties.getGovernance().getArchive().setLifecycleRetentionDays(365);
        GovernanceReportSnapshotEntity snapshot = snapshot("snap-1");
        String payload = "{\"governanceReport\":{},\"trendReport\":{},\"hourlyCapacity\":{}}";
        String checksum = sha256(payload);
        GovernanceSnapshotArchiveResult result = new GovernanceSnapshotArchiveResult(
                "ARCHIVED", "LOCAL", "/tmp/snap-1.json", null, "snap-1.json", null,
                checksum, payload.length());

        GovernanceArchiveObjectEntity created = service.recordArchived(snapshot, payload, result).orElseThrow();

        assertThat(created.getId()).hasSize(64);
        assertThat(created.getSnapshotId()).isEqualTo("snap-1");
        assertThat(created.getTarget()).isEqualTo("LOCAL");
        assertThat(created.getObjectKey()).isEqualTo("snap-1.json");
        assertThat(created.getChecksumSha256()).isEqualTo(checksum);
        assertThat(created.getSizeBytes()).isEqualTo(payload.length());
        assertThat(created.getVerificationStatus()).isEqualTo("UNVERIFIED");
        assertThat(created.getRestoreStatus()).isEqualTo("UNVERIFIED");
        assertThat(created.getLifecyclePolicy()).isEqualTo("local-retain-365d");
        assertThat(created.getLifecycleExpiresAt())
                .isEqualTo(LocalDateTime.now(clock).plusDays(365));
        LocalDateTime archivedAt = created.getArchivedAt();
        created.setVerificationStatus("VERIFIED");

        GovernanceArchiveObjectEntity retried = service.recordArchived(snapshot, payload, result).orElseThrow();
        assertThat(retried.getVerificationStatus()).isEqualTo("VERIFIED");
        assertThat(retried.getArchivedAt()).isEqualTo(archivedAt);

        GovernanceSnapshotArchiveResult changed = new GovernanceSnapshotArchiveResult(
                "ARCHIVED", "LOCAL", "/tmp/snap-1.json", null, "snap-1.json", null,
                sha256(payload + "changed"), payload.length() + 7);
        GovernanceArchiveObjectEntity updated = service.recordArchived(snapshot, payload, changed).orElseThrow();
        assertThat(updated.getVerificationStatus()).isEqualTo("UNVERIFIED");
        assertThat(updated.getRestoreStatus()).isEqualTo("UNVERIFIED");
        assertThat(updated.getChecksumSha256()).isEqualTo(sha256(payload + "changed"));
    }

    @Test
    void verifiesChecksumAndRestorablePayloadThenDetectsCorruptionAndMissingObject() throws Exception {
        String payload = "{\"governanceReport\":{},\"trendReport\":{},\"hourlyCapacity\":{}}";
        byte[] bytes = payload.getBytes(StandardCharsets.UTF_8);
        GovernanceArchiveObjectEntity entity = indexedEntity("obj-1", "LOCAL", bytes);
        stored.put(entity.getId(), entity);
        when(archiveService.readArchivedObject("LOCAL", entity.getLocation(),
                entity.getObjectKey(), entity.getBucket())).thenReturn(bytes);

        GovernanceArchiveVerificationResult verified = service.verify("obj-1");
        assertThat(verified.status()).isEqualTo("VERIFIED");
        assertThat(verified.checksumMatches()).isTrue();
        assertThat(verified.sizeMatches()).isTrue();
        assertThat(verified.restoreRequested()).isFalse();
        assertThat(entity.getVerificationCount()).isEqualTo(1);
        assertThat(entity.getRestoreStatus()).isEqualTo("UNVERIFIED");

        GovernanceArchiveVerificationResult restored = service.restoreVerify("obj-1");
        assertThat(restored.restoreVerified()).isTrue();
        assertThat(restored.restoreStatus()).isEqualTo("VERIFIED");
        assertThat(entity.getLastRestoreVerifiedAt()).isEqualTo(LocalDateTime.now(clock));
        assertThat(entity.getRestoreVerificationCount()).isEqualTo(1);

        byte[] corrupted = "{\"governanceReport\":{},\"trendReport\":{},\"hourlyCapacity\":[]}!"
                .getBytes(StandardCharsets.UTF_8);
        when(archiveService.readArchivedObject("LOCAL", entity.getLocation(),
                entity.getObjectKey(), entity.getBucket())).thenReturn(corrupted);
        GovernanceArchiveVerificationResult failed = service.restoreVerify("obj-1");
        assertThat(failed.status()).isEqualTo("CORRUPTED");
        assertThat(failed.error()).contains("checksum_mismatch");
        assertThat(failed.restoreStatus()).isEqualTo("FAILED");

        when(archiveService.readArchivedObject("LOCAL", entity.getLocation(),
                entity.getObjectKey(), entity.getBucket()))
                .thenThrow(new GovernanceSnapshotArchiveService.ArchiveObjectMissingException("missing"));
        GovernanceArchiveVerificationResult missing = service.verify("obj-1");
        assertThat(missing.status()).isEqualTo("MISSING");
        assertThat(missing.error()).isEqualTo("missing");
    }

    @Test
    void filtersListsAggregatesStatsAndBuildsLifecyclePolicyPreview() {
        properties.getGovernance().getArchive().setMode("s3");
        properties.getGovernance().getArchive().setS3Bucket("archive-bucket");
        properties.getGovernance().getArchive().setS3Prefix("reports/daily/");
        properties.getGovernance().getArchive().setLifecycleRetentionDays(365);
        properties.getGovernance().getArchive().setS3LifecycleRuleId("relay-archives");
        byte[] bytes = "{}".getBytes(StandardCharsets.UTF_8);
        GovernanceArchiveObjectEntity s3 = indexedEntity("s3-1", "S3", bytes);
        s3.setBucket("archive-bucket");
        s3.setLifecyclePolicy("s3-lifecycle:relay-archives");
        s3.setLifecycleRetentionDays(365);
        s3.setLifecycleExpiresAt(LocalDateTime.now(clock).minusDays(1));
        s3.setVerificationStatus("VERIFIED");
        s3.setRestoreStatus("VERIFIED");
        GovernanceArchiveObjectEntity local = indexedEntity("local-1", "LOCAL", bytes);
        local.setLifecycleRetentionDays(0);
        local.setLifecycleExpiresAt(null);
        local.setLifecyclePolicy("local-forever");
        local.setVerificationStatus("CORRUPTED");
        stored.put(s3.getId(), s3);
        stored.put(local.getId(), local);

        List<GovernanceArchiveObjectEntity> filtered =
                service.list("S3", "VERIFIED", null, "EXPIRED", null, 10);
        assertThat(filtered).containsExactly(s3);
        assertThat(service.list(null, null, null, "FOREVER", null, 10)).containsExactly(local);

        GovernanceArchiveObjectStats stats = service.stats();
        assertThat(stats.totalObjects()).isEqualTo(2L);
        assertThat(stats.failedVerificationObjects()).isEqualTo(1L);
        assertThat(stats.dueLifecycleObjects()).isEqualTo(1L);
        assertThat(stats.byTarget()).containsEntry("S3", 1L).containsEntry("LOCAL", 1L);
        assertThat(stats.byLifecycleState()).containsEntry("EXPIRED", 1L).containsEntry("FOREVER", 1L);

        GovernanceArchiveLifecyclePolicy policy = service.lifecyclePolicy();
        assertThat(policy.archiveMode()).isEqualTo("s3");
        assertThat(policy.retentionDays()).isEqualTo(365);
        assertThat(policy.s3LifecycleEnabled()).isTrue();
        assertThat(policy.s3Prefix()).isEqualTo("reports/daily/");
        assertThat(policy.s3LifecycleRule())
                .containsEntry("id", "relay-archives")
                .containsEntry("status", "Enabled")
                .containsEntry("expirationDays", 365);
    }

    @Test
    void batchVerificationPrioritizesUnverifiedObjectsAndRunsRestoreValidation() throws Exception {
        properties.getGovernance().getArchive().setVerificationBatchSize(2);
        properties.getGovernance().getArchive().setRestoreVerificationEnabled(true);
        String payload = "{\"governanceReport\":{},\"trendReport\":{},\"hourlyCapacity\":{}}";
        byte[] bytes = payload.getBytes(StandardCharsets.UTF_8);
        GovernanceArchiveObjectEntity first = indexedEntity("first", "LOCAL", bytes);
        GovernanceArchiveObjectEntity second = indexedEntity("second", "LOCAL", bytes);
        GovernanceArchiveObjectEntity third = indexedEntity("third", "LOCAL", bytes);
        first.setVerificationStatus("UNVERIFIED");
        second.setVerificationStatus("UNVERIFIED");
        third.setVerificationStatus("UNVERIFIED");
        stored.put(first.getId(), first);
        stored.put(second.getId(), second);
        stored.put(third.getId(), third);
        when(repository.findByVerificationStatusOrderByArchivedAtAsc("UNVERIFIED"))
                .thenReturn(List.of(first, second, third));
        when(repository.findAllByOrderByLastVerifiedAtAsc()).thenReturn(List.of());
        when(archiveService.readArchivedObject(any(), any(), any(), any())).thenReturn(bytes);

        List<GovernanceArchiveVerificationResult> results = service.verifyBatch(2);

        assertThat(results).hasSize(2).allSatisfy(result -> {
            assertThat(result.status()).isEqualTo("VERIFIED");
            assertThat(result.restoreRequested()).isTrue();
            assertThat(result.restoreVerified()).isTrue();
        });
        assertThat(third.getVerificationCount()).isZero();
        verify(archiveService, org.mockito.Mockito.times(2))
                .readArchivedObject(any(), any(), any(), any());
        verify(archiveService, never()).readArchivedObject("LOCAL", "outside", "x", null);
    }

    private GovernanceArchiveObjectEntity indexedEntity(String id, String target, byte[] bytes) {
        LocalDateTime now = LocalDateTime.now(clock);
        GovernanceArchiveObjectEntity entity = new GovernanceArchiveObjectEntity();
        entity.setId(id);
        entity.setSnapshotId("snap-" + id);
        entity.setTarget(target);
        entity.setLocation("/tmp/" + id + ".json");
        entity.setObjectKey(id + ".json");
        entity.setChecksumSha256(sha256(bytes));
        entity.setSizeBytes(bytes.length);
        entity.setVerificationStatus("UNVERIFIED");
        entity.setRestoreStatus("UNVERIFIED");
        entity.setLifecyclePolicy("local-retain-365d");
        entity.setLifecycleRetentionDays(365);
        entity.setLifecycleExpiresAt(now.plusDays(365));
        entity.setArchivedAt(now.minusDays(1));
        entity.setCreatedAt(now.minusDays(1));
        entity.setUpdatedAt(now.minusDays(1));
        return entity;
    }

    private GovernanceReportSnapshotEntity snapshot(String id) {
        GovernanceReportSnapshotEntity entity = new GovernanceReportSnapshotEntity();
        entity.setId(id);
        entity.setGeneratedAt(LocalDateTime.now(clock));
        return entity;
    }

    private String sha256(String value) {
        return sha256(value.getBytes(StandardCharsets.UTF_8));
    }

    private String sha256(byte[] value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value));
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }
}