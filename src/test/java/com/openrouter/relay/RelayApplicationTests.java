package com.openrouter.relay;

import com.openrouter.relay.audit.ManagementAuditEntity;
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
import com.openrouter.relay.model.UserEntity;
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
import com.openrouter.relay.session.SessionArchiveService;
import com.openrouter.relay.session.SessionConversationManager;
import com.openrouter.relay.session.SessionRetentionScheduler;
import com.openrouter.relay.session.SessionStore;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.Page;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;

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
    "spring.jpa.hibernate.ddl-auto=create-drop"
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



    @Test
    void contextLoadsAndModelRegistrySeedsDefaults() {
        assertThat(modelRepository.count()).isGreaterThanOrEqualTo(6);
        List<ModelInfo> models = modelRegistry.listEnabled();
        assertThat(models).extracting(ModelInfo::getId)
                .contains("z-ai/glm-5.3:free", "nvidia/nemotron-3.5-super-vl:free");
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
}
