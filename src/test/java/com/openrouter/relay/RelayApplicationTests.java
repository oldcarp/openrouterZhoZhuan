package com.openrouter.relay;

import com.openrouter.relay.audit.ManagementAuditEntity;
import com.openrouter.relay.capacity.CapacityAdvisorService;
import com.openrouter.relay.capacity.CapacityHourlyReport;
import com.openrouter.relay.capacity.CapacityHourlyService;
import com.openrouter.relay.calibration.CalibrationExperimentEntity;
import com.openrouter.relay.calibration.CalibrationExperimentEvaluation;
import com.openrouter.relay.calibration.CalibrationExperimentObservationService;
import com.openrouter.relay.calibration.CalibrationExperimentPlanReport;
import com.openrouter.relay.calibration.CalibrationExperimentPlanRepository;
import com.openrouter.relay.calibration.CalibrationExperimentPlanService;
import com.openrouter.relay.calibration.CalibrationExperimentPlanSpec;
import com.openrouter.relay.calibration.CalibrationExperimentReport;
import com.openrouter.relay.calibration.CalibrationExperimentRepository;
import com.openrouter.relay.calibration.CalibrationExperimentService;
import com.openrouter.relay.calibration.CalibrationExperimentSpec;
import com.openrouter.relay.calibration.CalibrationReport;
import com.openrouter.relay.calibration.ThresholdCalibrationService;
import com.openrouter.relay.capacity.CapacityForecastReport;
import com.openrouter.relay.capacity.CapacityForecastService;
import com.openrouter.relay.capacity.CapacityReport;
import com.openrouter.relay.config.RelayProperties;
import com.openrouter.relay.governance.GovernanceArchiveObjectEntity;
import com.openrouter.relay.governance.GovernanceArchiveObjectRepository;
import com.openrouter.relay.governance.GovernanceArchiveObjectService;
import com.openrouter.relay.governance.GovernanceArchiveVerificationResult;
import com.openrouter.relay.governance.GovernanceSnapshotArchiveResult;
import com.openrouter.relay.governance.GovernanceSnapshotArchiveService;
import com.openrouter.relay.governance.DataGovernanceExportService;
import com.openrouter.relay.governance.DataGovernanceService;
import com.openrouter.relay.governance.DataGovernanceTrendService;
import com.openrouter.relay.governance.GovernanceTrendReport;
import com.openrouter.relay.governance.GovernanceCleanupResult;
import com.openrouter.relay.governance.GovernanceReport;
import com.openrouter.relay.governance.GovernanceReportSnapshotEntity;
import com.openrouter.relay.governance.GovernanceSnapshotPayload;
import com.openrouter.relay.governance.GovernanceSnapshotService;
import com.openrouter.relay.governance.GovernanceSnapshotVisualizer;
import com.openrouter.relay.audit.ManagementAuditService;
import com.openrouter.relay.auth.ApiKeyManagementService;
import com.openrouter.relay.auth.AuthResult;
import com.openrouter.relay.auth.AuthService;
import com.openrouter.relay.auth.AuthenticatedKey;
import com.openrouter.relay.model.ApiKeyEntity;
import com.openrouter.relay.model.ArchivedSessionEntity;
import com.openrouter.relay.model.ArchivedSessionRepository;
import com.openrouter.relay.model.ChatRequest;
import com.openrouter.relay.model.Message;
import com.openrouter.relay.model.ModelInfo;
import com.openrouter.relay.model.ModelRegistry;
import com.openrouter.relay.model.ModelRepository;
import com.openrouter.relay.model.Session;
import com.openrouter.relay.model.SessionEntity;
import com.openrouter.relay.model.SessionRepository;
import com.openrouter.relay.metrics.RelayMetrics;
import com.openrouter.relay.model.UserEntity;
import com.openrouter.relay.operations.OperationalEventService;
import com.openrouter.relay.operations.OperationalEventSpec;
import com.openrouter.relay.operations.OperationalEventSummary;
import com.openrouter.relay.operations.OperationalMetricsService;
import com.openrouter.relay.policy.EffectivePolicy;
import com.openrouter.relay.policy.PolicyScope;
import com.openrouter.relay.policy.PolicyService;
import com.openrouter.relay.policy.PolicySpec;
import com.openrouter.relay.quota.QuotaAdministrationService;
import com.openrouter.relay.quota.QuotaLedger;
import com.openrouter.relay.scheduler.fallback.SwitchAuditService;
import com.openrouter.relay.scheduler.fallback.SwitchQuery;
import com.openrouter.relay.scheduler.fallback.SwitchRecord;
import com.openrouter.relay.scheduler.fallback.SwitchRecordRepository;
import com.openrouter.relay.scheduler.fallback.SwitchRecorder;
import com.openrouter.relay.scheduler.fallback.SwitchStatistics;
import com.openrouter.relay.scheduler.rule.SchedulingRuleConfiguration;
import com.openrouter.relay.scheduler.rule.SchedulingRuleService;
import com.openrouter.relay.scheduler.rule.SchedulingRuleSpec;
import com.openrouter.relay.scheduler.strategy.RequestType;
import com.openrouter.relay.scheduler.strategy.ResolvedScoringRule;
import com.openrouter.relay.scheduler.strategy.SchedulingContext;
import com.openrouter.relay.session.SessionArchiveService;
import com.openrouter.relay.session.SessionConversationManager;
import com.openrouter.relay.session.SessionRetentionScheduler;
import com.openrouter.relay.session.SessionStore;
import com.openrouter.relay.traffic.ModelTrafficProfile;
import com.openrouter.relay.traffic.ModelTrafficStatsService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.Page;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(classes = RelayApplication.class, properties = {
    "spring.datasource.url=jdbc:sqlite:target/test-relay.db",
    "spring.jpa.hibernate.ddl-auto=create-drop",
    "relay.governance.archive.local-directory=target/test-governance-snapshots"
})
class RelayApplicationTests {

    @Autowired
    private ModelRegistry modelRegistry;

    @Autowired
    private ModelRepository modelRepository;

    @Autowired
    private SessionStore sessionStore;

    @Autowired
    private SessionRepository sessionRepository;

    @Autowired
    private ArchivedSessionRepository archivedSessionRepository;

    @Autowired
    private SessionRetentionScheduler sessionRetentionScheduler;

    @Autowired
    private SessionArchiveService sessionArchiveService;

    @Autowired
    private QuotaLedger quotaLedger;

    @Autowired
    private QuotaAdministrationService quotaAdministrationService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private PolicyService policyService;

    @Autowired
    private AuthService authService;

    @Autowired
    private ApiKeyManagementService apiKeyManagementService;

    @Autowired
    private ManagementAuditService auditService;

    @Autowired
    private SwitchRecorder switchRecorder;

    @Autowired
    private SwitchAuditService switchAuditService;

    @Autowired
    private SwitchRecordRepository switchRecordRepository;

    @Autowired
    private SchedulingRuleService schedulingRuleService;

    @Autowired
    private ModelTrafficStatsService trafficStatsService;

    @Autowired
    private CapacityAdvisorService capacityAdvisorService;

    @Autowired
    private CapacityForecastService capacityForecastService;

    @Autowired
    private CapacityHourlyService capacityHourlyService;

    @Autowired
    private DataGovernanceService dataGovernanceService;

    @Autowired
    private DataGovernanceTrendService dataGovernanceTrendService;

    @Autowired
    private DataGovernanceExportService dataGovernanceExportService;

    @Autowired
    private GovernanceSnapshotService governanceSnapshotService;

    @Autowired
    private GovernanceSnapshotVisualizer governanceSnapshotVisualizer;

    @Autowired
    private RelayMetrics relayMetrics;

    @Autowired
    private OperationalMetricsService operationalMetricsService;

    @Autowired
    private OperationalEventService operationalEventService;

    @Autowired
    private ThresholdCalibrationService thresholdCalibrationService;

    @Autowired
    private CalibrationExperimentService calibrationExperimentService;

    @Autowired
    private CalibrationExperimentObservationService calibrationExperimentObservationService;

    @Autowired
    private CalibrationExperimentRepository calibrationExperimentRepository;

    @Autowired
    private CalibrationExperimentPlanService calibrationExperimentPlanService;

    @Autowired
    private CalibrationExperimentPlanRepository calibrationExperimentPlanRepository;

    @Autowired
    private RelayProperties relayProperties;

    @Autowired
    private GovernanceSnapshotArchiveService governanceSnapshotArchiveService;

    @Autowired
    private GovernanceArchiveObjectService governanceArchiveObjectService;

    @Autowired
    private GovernanceArchiveObjectRepository governanceArchiveObjectRepository;

    @Test
    void contextLoadsAndModelRegistrySeedsDefaults() {
        assertThat(modelRepository.count()).isGreaterThanOrEqualTo(6);
        List<ModelInfo> models = modelRegistry.listEnabled();
        assertThat(models).extracting(ModelInfo::getId)
                .contains("z-ai/glm-5.3:free", "~z-ai/glm-latest:free");
        assertThat(models).allMatch(model -> Boolean.TRUE.equals(model.getChinaAvailable()));
    }

    @Test
    void persistsModelControlsAndAdministrativeQuotaAdjustments() {
        ModelInfo originalModel = modelRegistry.listEnabled().get(0);
        String modelId = originalModel.getId();
        String originalPriority = originalModel.getPriority();
        try {
            assertThat(modelRegistry.updateEnabled(modelId, false).orElseThrow().isEnabled()).isFalse();
            assertThat(modelRegistry.listEnabled()).extracting(ModelInfo::getId).doesNotContain(modelId);
            modelRegistry.updateEnabled(modelId, true);

            assertThat(modelRegistry.updatePriority(modelId, 99).orElseThrow().getPriority()).isEqualTo("99");
            modelRegistry.updatePriority(modelId, Integer.parseInt(originalPriority));
            LocalDateTime until = LocalDateTime.now().plusMinutes(5);
            modelRegistry.updateRateLimit(modelId, until);
            assertThat(modelRegistry.find(modelId).orElseThrow().getRateLimitedUntil()).isAfter(LocalDateTime.now());
            modelRegistry.clearRateLimit(modelId);
            assertThat(modelRegistry.find(modelId).orElseThrow().getRateLimitedUntil()).isNull();
        } finally {
            modelRegistry.updateEnabled(modelId, true);
            modelRegistry.updatePriority(modelId, Integer.parseInt(originalPriority));
            modelRegistry.clearRateLimit(modelId);
        }

        String suffix = UUID.randomUUID().toString().substring(0, 8);
        AuthResult registered = authService.register("quota_admin_" + suffix,
                "quota_admin_" + suffix + "@example.test", "password123");
        String keyId = registered.getApiKeyId();
        QuotaAdministrationService.QuotaSnapshot adjusted = quotaAdministrationService.adjust(
                keyId, 100, 2, false);
        assertThat(adjusted.effectivePolicy().dailyTokenLimit()).isEqualTo(100);
        assertThat(adjusted.effectivePolicy().requestWindowLimit()).isEqualTo(2);

        quotaLedger.record(keyId, "model-quota-admin", 60);
        assertThat(quotaAdministrationService.snapshot(keyId).totalUsedTokens()).isEqualTo(60);
        assertThat(quotaAdministrationService.adjust(keyId, null, null, true).totalUsedTokens()).isZero();
    }
    @Test
    void managesApiKeyLifecycleAndPersistsManagementAudit() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        AuthResult registered = authService.register("ops_" + suffix,
                "ops_" + suffix + "@example.test", "password123");
        String keyId = registered.getApiKeyId();
        String token = registered.getToken();
        ApiKeyEntity created = apiKeyManagementService.find(keyId);
        assertThat(created.isEnabled()).isTrue();
        assertThat(created.getRateLimitRpm()).isZero();

        apiKeyManagementService.updateExpiry(keyId, LocalDateTime.now().minusMinutes(1));
        assertThatThrownBy(() -> authService.authenticate("Bearer " + token))
                .isInstanceOf(com.openrouter.relay.exception.ApiException.class)
                .hasMessageContaining("过期");

        apiKeyManagementService.updateExpiry(keyId, LocalDateTime.now().plusDays(1));
        apiKeyManagementService.updateRateLimit(keyId, 7);
        AuthenticatedKey authenticated = authService.authenticate("Bearer " + token);
        assertThat(authenticated.getKey().getRateLimitRpm()).isEqualTo(7);
        assertThat(authenticated.getKey().getExpiresAt()).isAfter(LocalDateTime.now());

        apiKeyManagementService.revoke(keyId);
        assertThatThrownBy(() -> authService.authenticate("Bearer " + token))
                .isInstanceOf(com.openrouter.relay.exception.ApiException.class)
                .hasMessageContaining("停用");

        MockHttpServletRequest auditRequest = new MockHttpServletRequest();
        UserEntity actor = new UserEntity();
        actor.setId(registered.getUserId());
        auditRequest.setAttribute("relay.user", actor);
        auditRequest.setAttribute("relay.apiKey", apiKeyManagementService.find(keyId));
        auditService.record(auditRequest, "test.api_key.lifecycle", "API_KEY", keyId,
                Map.of("step", "complete"));
        var auditPage = auditService.search(registered.getUserId(),
                "test.api_key.lifecycle", "API_KEY", 0, 20);
        assertThat(auditPage.getTotalElements()).isEqualTo(1);
        ManagementAuditEntity audit = auditPage.getContent().get(0);
        assertThat(audit.getActorApiKeyId()).isEqualTo(keyId);
        assertThat(auditService.details(audit)).containsEntry("step", "complete");
        var unfiltered = auditService.search(null, null, "API_KEY", 0, 100);
        assertThat(unfiltered.getTotalElements()).isGreaterThanOrEqualTo(1);
    }
    @Test
    void appliesApiKeyPolicyToDailyQuotaAndRequestWindow() {
        String apiKeyId = "quota-policy-" + UUID.randomUUID();
        policyService.upsert(PolicyScope.API_KEY, apiKeyId,
                new PolicySpec(100, 2, 2, 3.0D, true));

        EffectivePolicy effective = policyService.resolveForApiKey(apiKeyId);
        assertThat(effective.dailyTokenLimit()).isEqualTo(100);
        assertThat(effective.requestWindowLimit()).isEqualTo(2);
        assertThat(effective.schedulingPriorityLimit()).isEqualTo(2);
        assertThat(effective.schedulingWeight()).isEqualTo(3.0D);

        quotaLedger.record(apiKeyId, "model-policy", 60);
        assertThat(quotaLedger.used(apiKeyId, "model-policy")).isEqualTo(60);
        assertThat(quotaLedger.limit(apiKeyId, "model-policy")).isEqualTo(100);
        assertThat(quotaLedger.hasQuota(apiKeyId, "model-policy", 40)).isTrue();
        assertThat(quotaLedger.hasQuota(apiKeyId, "model-policy", 41)).isFalse();

        quotaLedger.record(apiKeyId, "model-policy", 60);
        assertThat(quotaLedger.used(apiKeyId, "model-policy")).isEqualTo(100);
        assertThat(quotaLedger.hasQuota(apiKeyId, "model-policy", 0)).isFalse();
    }
    @Test
    void recordsConcurrentQuotaUsageWithoutLostUpdates() throws Exception {
        String apiKeyId = "quota-concurrent-" + UUID.randomUUID();
        int requests = 24;
        int tokensPerRequest = 10;
        ExecutorService pool = Executors.newFixedThreadPool(8);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        try {
            for (int index = 0; index < requests; index++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    quotaLedger.record(apiKeyId, "model-atomic", tokensPerRequest);
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> future : futures) {
                future.get(10, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }

        assertThat(quotaLedger.used(apiKeyId, "model-atomic"))
                .isEqualTo(requests * tokensPerRequest);
        Integer rows = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM api_key_quotas WHERE api_key_id = ? AND model_id = ?",
                Integer.class, apiKeyId, "model-atomic");
        assertThat(rows).isEqualTo(1);
    }
    @Test
    void listsRestoresAndManuallyCleansArchivedSession() {
        Session created = sessionStore.create("archive-admin-user", "archive-admin-key");
        sessionStore.append(created.getId(),
                Message.builder().role("user").content("archive one").build(), "model-a");
        sessionStore.append(created.getId(),
                Message.builder().role("assistant").content("archive answer").build(), "model-a");
        LocalDateTime now = LocalDateTime.now();
        SessionEntity stale = sessionRepository.findById(created.getId()).orElseThrow();
        stale.setUpdatedAt(now.minusDays(10));
        stale.setExpiresAt(now.plusDays(20));
        sessionRepository.save(stale);
        sessionRetentionScheduler.maintainSessions();

        assertThat(sessionArchiveService.listArchived("archive-admin-user", 0, 20).getContent())
                .extracting(ArchivedSessionEntity::getId).contains(created.getId());
        ArchivedSessionEntity archived = sessionArchiveService.findArchived(created.getId());
        assertThat(sessionArchiveService.messages(archived))
                .extracting(Message::getContent).containsExactly("archive one", "archive answer");
        SessionArchiveService.ArchiveStats stats = sessionArchiveService.stats();
        assertThat(stats.archivedSessions()).isGreaterThanOrEqualTo(1);
        assertThat(stats.archivedTotalMessages()).isGreaterThanOrEqualTo(2);

        Session restored = sessionArchiveService.restore(created.getId());

        assertThat(restored.getStatus()).isEqualTo("active");
        assertThat(restored.getMessages()).extracting(Message::getContent)
                .containsExactly("archive one", "archive answer");
        assertThat(restored.getUpdatedAt()).isAfter(now.minusMinutes(1));
        assertThat(restored.getExpiresAt()).isAfter(now.plusDays(29));
        assertThat(sessionRepository.findById(created.getId())).isPresent();
        assertThat(archivedSessionRepository.findById(created.getId())).isEmpty();

        SessionEntity staleAgain = sessionRepository.findById(created.getId()).orElseThrow();
        staleAgain.setUpdatedAt(now.minusDays(10));
        staleAgain.setExpiresAt(now.plusDays(20));
        sessionRepository.save(staleAgain);
        sessionRetentionScheduler.maintainSessions();
        SessionArchiveService.CleanupResult cleanup = sessionArchiveService.cleanup(
                now.plusSeconds(1), null, 100, false);

        assertThat(cleanup.deleted()).isGreaterThanOrEqualTo(1);
        assertThat(archivedSessionRepository.findById(created.getId())).isEmpty();
    }
    @Test
    void archivesInactiveSessionAndRestoresItWhenConversationContinues() {
        Session created = sessionStore.create("archive-user", "archive-key");
        LocalDateTime now = LocalDateTime.now();
        SessionEntity stale = sessionRepository.findById(created.getId()).orElseThrow();
        stale.setUpdatedAt(now.minusDays(10));
        stale.setExpiresAt(now.plusDays(20));
        sessionRepository.save(stale);

        sessionRetentionScheduler.maintainSessions();

        assertThat(sessionRepository.findById(created.getId())).isEmpty();
        assertThat(archivedSessionRepository.findById(created.getId())).isPresent();
        Session archived = sessionStore.find(created.getId()).orElseThrow();
        assertThat(archived.getStatus()).isEqualTo("archived");
        assertThat(sessionStore.list("archive-user")).extracting(Session::getId)
                .doesNotContain(created.getId());

        Session restored = sessionStore.append(created.getId(),
                Message.builder().role("user").content("继续归档会话").build(), "model-restored");

        assertThat(restored.getStatus()).isEqualTo("active");
        assertThat(restored.getMessages()).extracting(Message::getContent).containsExactly("继续归档会话");
        assertThat(sessionRepository.findById(created.getId())).isPresent();
        assertThat(archivedSessionRepository.findById(created.getId())).isEmpty();
        assertThat(sessionStore.list("archive-user")).extracting(Session::getId)
                .contains(created.getId());
    }

    @Test
    void restoresArchivedHistoryAndContinuesWithAnotherModel() {
        Session created = sessionStore.create("archive-continue-user", "archive-continue-key");
        sessionStore.append(created.getId(), Message.builder().role("user").content("first").build(), "model-a");
        sessionStore.append(created.getId(), Message.builder().role("assistant").content("first-answer").build(), "model-a");
        LocalDateTime now = LocalDateTime.now();
        SessionEntity stale = sessionRepository.findById(created.getId()).orElseThrow();
        stale.setUpdatedAt(now.minusDays(10));
        stale.setExpiresAt(now.plusDays(20));
        sessionRepository.save(stale);
        sessionRetentionScheduler.maintainSessions();

        SessionConversationManager manager = new SessionConversationManager(sessionStore);
        ChatRequest request = ChatRequest.builder().sessionId(created.getId())
                .messages(List.of(Message.builder().role("user").content("second").build()))
                .build();
        SessionConversationManager.SessionTurn turn = manager.begin(
                request, "archive-continue-user", "archive-continue-key");

        assertThat(request.getMessages()).extracting(Message::getContent)
                .containsExactly("first", "first-answer", "second");
        turn.complete("model-b", Message.builder().role("assistant").content("second-answer").build());

        Session restored = sessionStore.find(created.getId()).orElseThrow();
        assertThat(restored.getStatus()).isEqualTo("active");
        assertThat(restored.getMessages()).extracting(Message::getContent)
                .containsExactly("first", "first-answer", "second", "second-answer");
        assertThat(restored.getCurrentModel()).isEqualTo("model-b");
        assertThat(archivedSessionRepository.findById(created.getId())).isEmpty();
    }

    @Test
    void searchesPagesAndAggregatesPersistedSwitchAudit() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String userId = "switch-user-" + suffix;
        String sessionOne = "switch-session-1-" + suffix;
        String sessionTwo = "switch-session-2-" + suffix;
        String sessionThree = "switch-session-3-" + suffix;
        LocalDateTime now = LocalDateTime.now();
        switchRecorder.record(new SwitchRecord(null, now.minusMinutes(3), sessionOne,
                "model-a", "model-b", "rate_limit", "success", userId, "key-" + suffix,
                429, "rate_limited", "limited", 1000L, 1));
        switchRecorder.record(new SwitchRecord(null, now.minusMinutes(2), sessionTwo,
                "model-b", "model-c", "region_blocked", "success", userId, "key-" + suffix,
                403, "region_blocked", "region", 0L, 0));
        switchRecorder.record(new SwitchRecord(null, now.minusMinutes(1), sessionThree,
                "model-a", "model-c", "timeout", "success", userId, "key-2-" + suffix,
                502, "upstream_error", "timeout", 0L, 0));

        SwitchQuery scoped = new SwitchQuery(null, null, null, null, null, userId,
                null, null, null, null);
        Page<SwitchRecord> page = switchAuditService.search(new SwitchQuery(
                null, "model-a", null, null, null, userId, null, null, null, null), 0, 1);
        assertThat(page.getTotalElements()).isEqualTo(2);
        assertThat(page.getTotalPages()).isEqualTo(2);
        assertThat(page.getContent()).singleElement().satisfies(item -> {
            assertThat(item.id()).isNotNull();
            assertThat(item.sessionId()).isEqualTo(sessionThree);
            assertThat(item.userId()).isEqualTo(userId);
            assertThat(item.reason()).isEqualTo("timeout");
            assertThat(item.upstreamStatus()).isEqualTo(502);
            assertThat(item.errorType()).isEqualTo("upstream_error");
        });
        assertThat(switchAuditService.search(scoped, 0, 500).getSize()).isEqualTo(100);

        SwitchQuery region = new SwitchQuery(null, null, null, null, null, userId,
                null, 403, null, null);
        assertThat(switchAuditService.list(region, 100)).singleElement()
                .satisfies(item -> assertThat(item.sessionId()).isEqualTo(sessionTwo));

        LocalDateTime from = now.minusMinutes(2).minusSeconds(30);
        SwitchQuery recent = new SwitchQuery(null, null, null, null, null, userId,
                null, null, from, now.plusMinutes(1));
        assertThat(switchAuditService.search(recent, 0, 20).getTotalElements()).isEqualTo(2);

        SwitchStatistics stats = switchAuditService.stats(scoped);
        assertThat(stats.total()).isEqualTo(3);
        assertThat(stats.totalRetries()).isEqualTo(1);
        assertThat(stats.totalBackoffMillis()).isEqualTo(1000);
        assertThat(stats.averageBackoffMillis()).isCloseTo(333.333D, org.assertj.core.data.Offset.offset(0.01D));
        assertThat(stats.firstSwitchAt()).isBefore(stats.lastSwitchAt());
        assertThat(stats.byReason())
                .containsEntry("rate_limit", 1L)
                .containsEntry("region_blocked", 1L)
                .containsEntry("timeout", 1L);
        assertThat(stats.byStatus()).containsEntry("success", 3L);
        assertThat(stats.byFromModel()).containsEntry("model-a", 2L).containsEntry("model-b", 1L);
        assertThat(stats.byToModel()).containsEntry("model-b", 1L).containsEntry("model-c", 2L);
        assertThat(stats.byUpstreamStatus())
                .containsEntry("429", 1L)
                .containsEntry("403", 1L)
                .containsEntry("502", 1L);
        assertThat(switchRecordRepository.findAll().stream()
                .filter(entity -> userId.equals(entity.getUserId()))
                .count()).isEqualTo(3);
    }
    @Test
    void persistsSchedulingRuleOverrideAndResolvesCanaryWeights() {
        SchedulingContext context = new SchedulingContext(
                "text", "rule-key", 100, 0, 1.0D, 1_000, RequestType.STANDARD);
        try {
            SchedulingRuleConfiguration defaults = schedulingRuleService.get("health");
            assertThat(defaults.overridden()).isFalse();
            assertThat(defaults.baseWeight()).isEqualTo(2.0D);

            schedulingRuleService.upsert("health",
                    new SchedulingRuleSpec(4.5D, 8.5D, 100, true, "integration canary"));
            SchedulingRuleConfiguration saved = schedulingRuleService.get("health");
            assertThat(saved.overridden()).isTrue();
            assertThat(saved.baseWeight()).isEqualTo(4.5D);
            assertThat(saved.canaryWeight()).isEqualTo(8.5D);
            assertThat(saved.canaryPercent()).isEqualTo(100);
            ResolvedScoringRule resolved = schedulingRuleService.resolve("health", 2.0D, context);
            assertThat(resolved.canaryApplied()).isTrue();
            assertThat(resolved.baseWeight()).isEqualTo(4.5D);
            assertThat(resolved.effectiveWeight()).isEqualTo(8.5D);
            Integer rows = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM relay_scheduling_rules WHERE name = 'health'", Integer.class);
            assertThat(rows).isEqualTo(1);

            schedulingRuleService.upsert("health",
                    new SchedulingRuleSpec(4.5D, 8.5D, 0, true, null));
            ResolvedScoringRule baseline = schedulingRuleService.resolve("health", 2.0D, context);
            assertThat(baseline.canaryApplied()).isFalse();
            assertThat(baseline.effectiveWeight()).isEqualTo(4.5D);
        } finally {
            schedulingRuleService.reset("health");
        }
        assertThat(schedulingRuleService.get("health").overridden()).isFalse();
    }

    @Test
    void persistsTrafficStatsAndBuildsCapacityReport() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String modelId = "traffic-model-" + suffix;
        String apiKeyId = "traffic-key-" + suffix;

        trafficStatsService.recordAttempt(modelId, true, 120L, null, null);
        trafficStatsService.recordAttempt(modelId, false, 360L, "rate_limited", 429);
        trafficStatsService.recordAttempt(modelId, true, 80L, null, null, "text", "TOOL_CALL");
        trafficStatsService.recordAttempt(modelId, true, 90L, null, null, "text", "STANDARD");

        ModelTrafficProfile profile = trafficStatsService.profile(modelId);
        assertThat(profile.attempts()).isEqualTo(4);
        assertThat(profile.successes()).isEqualTo(3);
        assertThat(profile.failures()).isEqualTo(1);
        assertThat(profile.rateLimited()).isEqualTo(1);
        assertThat(profile.maxLatencyMillis()).isEqualTo(360);
        Integer rows = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM model_traffic_daily WHERE model_id = ?", Integer.class, modelId);
        assertThat(rows).isEqualTo(1);

        quotaLedger.record(apiKeyId, modelId, 250);
        CapacityReport report = capacityAdvisorService.report(7);
        CapacityReport.ModelCapacityProfile modelProfile = report.models().stream()
                .filter(model -> modelId.equals(model.modelId()))
                .findFirst().orElseThrow();
        assertThat(modelProfile.attempts()).isEqualTo(4);
        assertThat(modelProfile.rateLimited()).isEqualTo(1);
        assertThat(modelProfile.usedTokens()).isEqualTo(250);
        assertThat(modelProfile.quotaRequests()).isEqualTo(1);

        CapacityForecastReport forecast = capacityForecastService.report(7, 3);
        assertThat(forecast.historyAttempts()).isGreaterThanOrEqualTo(4);
        assertThat(forecast.dailyForecast()).hasSize(3);
        assertThat(forecast.breakdowns()).anySatisfy(item -> {
            assertThat(item.pool()).isEqualTo("text");
            assertThat(item.requestType()).isEqualTo("TOOL_CALL");
        });
    }

    @Test
    void exposesGovernanceReportAndDryRunAcrossRealTables() {
        GovernanceReport report = dataGovernanceService.report();
        assertThat(report.datasets()).extracting(GovernanceReport.DatasetSnapshot::dataset)
                .containsExactly("audit", "switch", "traffic", "traffic_breakdown", "traffic_hourly",
                        "quota", "operations_event", "operations_metrics", "archived_session",
                        "governance_snapshot");
        assertThat(report.datasets()).allSatisfy(dataset -> {
            assertThat(dataset.tableName()).isNotBlank();
            assertThat(dataset.totalRows()).isGreaterThanOrEqualTo(0);
        });

        GovernanceCleanupResult dryRun = dataGovernanceService.cleanup(true);
        assertThat(dryRun.dryRun()).isTrue();
        assertThat(dryRun.datasets()).hasSize(10)
                .allSatisfy(dataset -> assertThat(dataset.deletedRows()).isZero());
    }

    @Test
    void persistsOperationalSignalsAndBuildsCalibrationReport() {
        long entryBefore = operationalMetricsService.summary(7).entryRequests();
        relayMetrics.recordEntryRequest();
        long entryAfter = operationalMetricsService.summary(7).entryRequests();
        assertThat(entryAfter).isGreaterThan(entryBefore);

        OperationalEventSummary eventsBefore = operationalEventService.summary(7);
        operationalEventService.record(new OperationalEventSpec(
                "inspection", "success", "integration-test", null, Map.of("probe", true)));
        OperationalEventSummary eventsAfter = operationalEventService.summary(7);
        assertThat(eventsAfter.total()).isGreaterThan(eventsBefore.total());

        CalibrationReport report = thresholdCalibrationService.report(7);
        assertThat(report.operationalMetrics().entryRequests()).isGreaterThanOrEqualTo(entryAfter);
        assertThat(report.operationalEvents().total()).isGreaterThanOrEqualTo(eventsAfter.total());
        assertThat(report.governanceDatasetCount()).isEqualTo(10);
        assertThat(report.recommendations()).hasSizeGreaterThanOrEqualTo(9);
        assertThat(report.recommendations())
                .extracting(recommendation -> recommendation.parameter())
                .contains("relay.alert.upstream-429-rate", "relay.alert.minimum-samples",
                        "relay.upstream-concurrency.max-requests");
    }

    @Test
    void buildsGovernanceTrendsAndStreamsPeriodExport() {
        String modelId = "export-model-" + UUID.randomUUID().toString().substring(0, 8);
        trafficStatsService.recordAttempt(modelId, true, 50L, null, null, "text", "STANDARD");

        GovernanceTrendReport trend = dataGovernanceTrendService.report(7, 3);
        assertThat(trend.currentPeriod()).hasSize(7);
        assertThat(trend.previousPeriod()).hasSize(7);
        assertThat(trend.comparisons()).hasSize(8);
        assertThat(trend.retentionRecommendations()).hasSize(10);
        assertThat(trend.capacityForecast().dailyForecast()).hasSize(3);

        ByteArrayOutputStream output = new ByteArrayOutputStream();
        long exported = dataGovernanceExportService.export("traffic_breakdown",
                LocalDate.now(), LocalDate.now(), 1000, "jsonl", output);
        assertThat(exported).isGreaterThanOrEqualTo(1);
        assertThat(output.toString(StandardCharsets.UTF_8)).contains(modelId).contains("\"request_type\":\"STANDARD\"");
    }

    @Test
    void createsGovernanceSnapshotRendersVisualReportAndExportsMetadata() {
        GovernanceReportSnapshotEntity snapshot = governanceSnapshotService.create("MANUAL");

        assertThat(snapshot.getDatasetCount()).isEqualTo(10);
        assertThat(snapshot.getArchiveStatus()).isEqualTo("ARCHIVED");
        assertThat(snapshot.getArchiveTarget()).isEqualTo("LOCAL");
        assertThat(snapshot.getArchiveLocation()).isNotBlank();
        assertThat(Path.of(snapshot.getArchiveLocation())).exists();
        assertThat(snapshot.getPayloadHash()).hasSize(64);
        assertThat(snapshot.getPayloadSizeBytes()).isGreaterThan(0);
        assertThat(snapshot.getPayloadJson())
                .contains("\"governanceReport\"")
                .contains("\"trendReport\"")
                .contains("\"hourlyCapacity\"");
        GovernanceSnapshotPayload payload = governanceSnapshotService.payload(snapshot);
        assertThat(payload.governanceReport().datasets()).hasSize(10);
        assertThat(payload.trendReport().currentPeriod()).hasSize(14);
        assertThat(payload.hourlyCapacity().hourlyForecast()).hasSize(24);

        String html = governanceSnapshotVisualizer.render(snapshot, payload);
        assertThat(html).contains("<!doctype html>").contains("<svg").contains("治理报表快照");

        ByteArrayOutputStream output = new ByteArrayOutputStream();
        long exported = dataGovernanceExportService.export("governance_snapshot",
                LocalDate.now(), LocalDate.now(), 1000, "jsonl", output);
        String json = output.toString(StandardCharsets.UTF_8);
        assertThat(exported).isGreaterThanOrEqualTo(1);
        assertThat(json).contains(snapshot.getId()).contains("\"payload_hash\"");
        assertThat(json).doesNotContain("\"payload_json\"");
    }

    @Test
    void persistsHourlyTokensCostLatencyHistogramAndExportsNewColumns() {
        String modelId = "hourly-usage-" + UUID.randomUUID().toString().substring(0, 8);
        trafficStatsService.recordAttemptWithUsage(modelId, true, 120L, null, null,
                "text", "TOOL_CALL", 100L, 50L, 150L, 0.015D);
        trafficStatsService.recordUsage(modelId, "text", "TOOL_CALL", 40L, 10L, 50L, 0.005D);

        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT attempts, prompt_tokens, completion_tokens, total_tokens, usage_samples, "
                        + "total_cost_usd, latency_le_250 FROM model_traffic_hourly WHERE model_id = ?",
                modelId);
        assertThat(((Number) row.get("attempts")).longValue()).isEqualTo(1L);
        assertThat(((Number) row.get("prompt_tokens")).longValue()).isEqualTo(140L);
        assertThat(((Number) row.get("completion_tokens")).longValue()).isEqualTo(60L);
        assertThat(((Number) row.get("total_tokens")).longValue()).isEqualTo(200L);
        assertThat(((Number) row.get("usage_samples")).longValue()).isEqualTo(2L);
        assertThat(((Number) row.get("total_cost_usd")).doubleValue()).isBetween(0.019D, 0.021D);
        assertThat(((Number) row.get("latency_le_250")).longValue()).isEqualTo(1L);

        CapacityHourlyReport report = capacityHourlyService.report(1, 2);
        assertThat(report.intervalCalibrations()).hasSize(3);
        assertThat(report.totalTokens()).isGreaterThanOrEqualTo(200L);

        ByteArrayOutputStream output = new ByteArrayOutputStream();
        long exported = dataGovernanceExportService.export("traffic_hourly",
                LocalDate.now(), LocalDate.now(), 10000, "jsonl", output);
        assertThat(exported).isGreaterThanOrEqualTo(1L);
        assertThat(output.toString(StandardCharsets.UTF_8))
                .contains(modelId)
                .contains("\"prompt_tokens\":\"140\"")
                .contains("\"total_tokens\":\"200\"")
                .contains("\"latency_le_250\":\"1\"");
    }

    @Test
    void buildsHourlyTrafficProfileAndForecastFromRealTable() {
        String modelId = "hourly-model-" + UUID.randomUUID().toString().substring(0, 8);
        trafficStatsService.recordAttempt(modelId, true, 120L, null, null, "text", "TOOL_CALL");
        trafficStatsService.recordAttempt(modelId, false, 400L, "rate_limited", 429, "text", "TOOL_CALL");

        CapacityHourlyReport report = capacityHourlyService.report(1, 3);

        assertThat(report.hourlySeries()).isNotEmpty();
        assertThat(report.totalAttempts()).isGreaterThanOrEqualTo(2);
        assertThat(report.timeOfDayProfile()).hasSize(24);
        assertThat(report.hourlyForecast()).hasSize(3);
        assertThat(report.notes()).contains("based_on_hourly_aggregates_with_time_of_day_profile");
        Integer rows = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM model_traffic_hourly WHERE model_id = ?", Integer.class, modelId);
        assertThat(rows).isGreaterThanOrEqualTo(1);

        ByteArrayOutputStream output = new ByteArrayOutputStream();
        long exported = dataGovernanceExportService.export("traffic_hourly",
                LocalDate.now(), LocalDate.now(), 1000, "jsonl", output);
        assertThat(exported).isGreaterThanOrEqualTo(1);
        assertThat(output.toString(StandardCharsets.UTF_8))
                .contains(modelId)
                .contains("\"pool\":\"text\"")
                .contains("\"request_type\":\"TOOL_CALL\"")
                .contains("\"hour_start\"");
    }

    @Test
    void indexesLocalArchiveObjectVerifiesChecksumAndRestoresFromDisk() throws Exception {
        RelayProperties.Governance.Archive archive = relayProperties.getGovernance().getArchive();
        String originalMode = archive.getMode();
        String originalDirectory = archive.getLocalDirectory();
        int originalRetention = archive.getLifecycleRetentionDays();
        Path directory = Path.of("target", "archive-index-" + UUID.randomUUID().toString().substring(0, 8));
        Files.createDirectories(directory);
        String payload = "{\"governanceReport\":{},\"trendReport\":{},\"hourlyCapacity\":{}}";
        GovernanceReportSnapshotEntity snapshot = new GovernanceReportSnapshotEntity();
        snapshot.setId("archive-snap-" + UUID.randomUUID().toString().substring(0, 8));
        snapshot.setGeneratedAt(LocalDateTime.now());
        String objectId = null;
        try {
            archive.setMode("local");
            archive.setLocalDirectory(directory.toAbsolutePath().toString());
            archive.setLifecycleRetentionDays(30);
            GovernanceSnapshotArchiveResult archived =
                    governanceSnapshotArchiveService.archive(snapshot, payload);
            assertThat(archived.archived()).isTrue();
            GovernanceArchiveObjectEntity indexed = governanceArchiveObjectService
                    .recordArchived(snapshot, payload, archived).orElseThrow();
            objectId = indexed.getId();
            assertThat(governanceArchiveObjectRepository.findById(objectId)).isPresent();
            assertThat(indexed.getChecksumSha256()).hasSize(64);
            assertThat(indexed.getLifecyclePolicy()).isEqualTo("local-retain-30d");
            assertThat(indexed.getLifecycleExpiresAt())
                    .isEqualTo(indexed.getArchivedAt().plusDays(30));

            GovernanceArchiveVerificationResult verified =
                    governanceArchiveObjectService.restoreVerify(objectId);
            assertThat(verified.status()).isEqualTo("VERIFIED");
            assertThat(verified.checksumMatches()).isTrue();
            assertThat(verified.sizeMatches()).isTrue();
            assertThat(verified.restoreRequested()).isTrue();
            assertThat(verified.restoreVerified()).isTrue();
            GovernanceArchiveObjectEntity stored =
                    governanceArchiveObjectRepository.findById(objectId).orElseThrow();
            assertThat(stored.getVerificationCount()).isEqualTo(1);
            assertThat(stored.getRestoreStatus()).isEqualTo("VERIFIED");
            assertThat(stored.getLastRestoreVerifiedAt()).isNotNull();
        } finally {
            archive.setMode(originalMode);
            archive.setLocalDirectory(originalDirectory);
            archive.setLifecycleRetentionDays(originalRetention);
            if (objectId != null) {
                governanceArchiveObjectRepository.deleteById(objectId);
            }
            Files.deleteIfExists(directory.resolve("governance-snapshot-placeholder"));
            if (Files.isDirectory(directory)) {
                try (var entries = Files.list(directory)) {
                    for (Path entry : entries.toList()) {
                        Files.deleteIfExists(entry);
                    }
                }
                Files.deleteIfExists(directory);
            }
        }
    }

    @Test
    void persistsScheduledCalibrationPlanAndRunsItThroughWorker() {
        LocalDateTime scheduledAt = LocalDateTime.now().plusHours(1);
        CalibrationExperimentPlanReport created = calibrationExperimentPlanService.create(
                new CalibrationExperimentPlanSpec("OBSERVATION", "relay.alert.minimum-samples",
                        20.0D, null, 60, 5, "integration plan", true, true,
                        null, null, 0.15D, null, null, scheduledAt),
                "integration-admin");
        assertThat(created.status()).isEqualTo("PENDING");
        assertThat(calibrationExperimentPlanRepository.findById(created.id())).isPresent();

        var stored = calibrationExperimentPlanRepository.findById(created.id()).orElseThrow();
        stored.setScheduledAt(LocalDateTime.now().minusSeconds(1));
        calibrationExperimentPlanRepository.save(stored);

        var results = calibrationExperimentPlanService.runDue();
        assertThat(results).filteredOn(result -> created.id().equals(result.planId()))
                .singleElement()
                .satisfies(result -> assertThat(result.action()).isEqualTo("STARTED"));

        CalibrationExperimentPlanReport running = calibrationExperimentPlanService.get(created.id());
        assertThat(running.status()).isEqualTo("RUNNING");
        assertThat(running.experiment()).isNotNull();
        assertThat(running.experiment().planId()).isEqualTo(created.id());
        try {
            calibrationExperimentService.stop(running.experimentId(), "integration cleanup");
        } finally {
            CalibrationExperimentPlanReport finished = calibrationExperimentPlanService.get(created.id());
            assertThat(finished.status()).isEqualTo("CANCELLED");
            assertThat(finished.experiment()).isNotNull();
            assertThat(finished.experiment().status()).isEqualTo("CANCELLED");
        }
    }

    @Test
    void runsPersistedCalibrationExperimentLifecycleAndRestoresRule() {
        SchedulingRuleConfiguration baseline = schedulingRuleService.getFresh("traffic_performance");
        double candidate = baseline.baseWeight() + 0.25D;
        try {
            CalibrationExperimentReport started = calibrationExperimentService.start(
                    new CalibrationExperimentSpec("CANARY", "scheduling.traffic_performance.weight",
                            candidate, 10, 60, 5, "integration"),
                    "integration-admin");
            assertThat(started.status()).isEqualTo("RUNNING");
            assertThat(started.canaryActive()).isTrue();
            SchedulingRuleConfiguration applied = schedulingRuleService.getFresh("traffic_performance");
            assertThat(applied.canaryWeight()).isEqualTo(candidate);
            assertThat(applied.canaryPercent()).isEqualTo(10);

            for (int index = 0; index < 5; index++) {
                calibrationExperimentObservationService.recordAttempt(
                        started.id(), "CONTROL", true, 100L, null, null);
                calibrationExperimentObservationService.recordAttempt(
                        started.id(), "TREATMENT", true, 120L, null, null);
            }
            Integer metricRows = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM calibration_experiment_metrics_daily WHERE experiment_id = ?",
                    Integer.class, started.id());
            assertThat(metricRows).isEqualTo(2);

            CalibrationExperimentEntity entity = calibrationExperimentRepository
                    .findById(started.id()).orElseThrow();
            entity.setEndsAt(LocalDateTime.now().minusSeconds(1));
            calibrationExperimentRepository.save(entity);
            CalibrationExperimentEvaluation evaluation = calibrationExperimentService.evaluate(started.id());
            assertThat(evaluation.changed()).isTrue();
            assertThat(evaluation.report().status()).isEqualTo("COMPLETED");
            assertThat(evaluation.report().outcome()).isEqualTo("candidate_eligible_for_review");
            assertThat(evaluation.report().metrics().treatment().attempts()).isEqualTo(5);
            assertThat(schedulingRuleService.getFresh("traffic_performance").overridden()).isFalse();

            CalibrationExperimentReport promoted = calibrationExperimentService.promote(started.id());
            assertThat(promoted.status()).isEqualTo("PROMOTED");
            SchedulingRuleConfiguration promotedRule = schedulingRuleService.getFresh("traffic_performance");
            assertThat(promotedRule.baseWeight()).isEqualTo(candidate);
            assertThat(promotedRule.canaryWeight()).isNull();
            assertThat(promotedRule.canaryPercent()).isZero();
        } finally {
            schedulingRuleService.reset("traffic_performance");
        }
    }
}
