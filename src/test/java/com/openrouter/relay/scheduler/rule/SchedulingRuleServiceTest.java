package com.openrouter.relay.scheduler.rule;

import com.openrouter.relay.config.RelayProperties;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.scheduler.strategy.RequestType;
import com.openrouter.relay.scheduler.strategy.ResolvedScoringRule;
import com.openrouter.relay.scheduler.strategy.SchedulingContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SchedulingRuleServiceTest {

    private final SchedulingRuleRepository repository = mock(SchedulingRuleRepository.class);
    private final Map<String, SchedulingRuleEntity> stored = new LinkedHashMap<>();
    private final SchedulingContext context = new SchedulingContext(
            "text", "key-1", 100, 0, 1.0D, 100, RequestType.STANDARD);
    private SchedulingRuleService service;

    @BeforeEach
    void setUp() {
        when(repository.findAll()).thenAnswer(invocation -> new ArrayList<>(stored.values()));
        when(repository.findById(any())).thenAnswer(invocation -> Optional.ofNullable(stored.get(invocation.getArgument(0))));
        when(repository.save(any(SchedulingRuleEntity.class))).thenAnswer(invocation -> {
            SchedulingRuleEntity entity = invocation.getArgument(0);
            stored.put(entity.getName(), entity);
            return entity;
        });
        doAnswer(invocation -> {
            SchedulingRuleEntity entity = invocation.getArgument(0);
            stored.remove(entity.getName());
            return null;
        }).when(repository).delete(any(SchedulingRuleEntity.class));
        RelayProperties properties = new RelayProperties();
        properties.getScheduling().setRuleCacheSeconds(60);
        service = new SchedulingRuleService(repository, properties);
    }

    @Test
    void listsBuiltInRulesAndUsesDefaultsWithoutOverrides() {
        List<SchedulingRuleConfiguration> rules = service.list();

        assertThat(rules).extracting(SchedulingRuleConfiguration::name)
                .containsExactly("quota_usage", "health", "priority", "context_fit", "model_cost", "traffic_performance", "request_type");
        SchedulingRuleConfiguration health = service.get("health");
        assertThat(health.defaultWeight()).isEqualTo(2.0D);
        assertThat(health.baseWeight()).isEqualTo(2.0D);
        assertThat(health.overridden()).isFalse();
        ResolvedScoringRule resolved = service.resolve("health", 2.0D, context);
        assertThat(resolved.enabled()).isTrue();
        assertThat(resolved.effectiveWeight()).isEqualTo(2.0D);
        assertThat(resolved.canaryApplied()).isFalse();
    }

    @Test
    void persistsOverrideInvalidatesCacheAndResetRestoresDefault() {
        assertThat(service.get("quota_usage").overridden()).isFalse();

        SchedulingRuleConfiguration saved = service.upsert("quota_usage",
                new SchedulingRuleSpec(4.5D, 9.0D, 0, true, "raise quota pressure"));
        assertThat(saved.overridden()).isTrue();
        assertThat(saved.baseWeight()).isEqualTo(4.5D);
        assertThat(saved.canaryWeight()).isEqualTo(9.0D);
        assertThat(service.resolve("quota_usage", 1.0D, context).effectiveWeight()).isEqualTo(4.5D);

        service.upsert("QUOTA_USAGE", new SchedulingRuleSpec(4.5D, 9.0D, 100, true, "full canary"));
        ResolvedScoringRule canary = service.resolve("quota_usage", 1.0D, context);
        assertThat(canary.canaryApplied()).isTrue();
        assertThat(canary.baseWeight()).isEqualTo(4.5D);
        assertThat(canary.canaryWeight()).isEqualTo(9.0D);
        assertThat(canary.effectiveWeight()).isEqualTo(9.0D);

        SchedulingRuleConfiguration reset = service.reset("quota_usage");
        assertThat(reset.overridden()).isFalse();
        assertThat(reset.baseWeight()).isEqualTo(1.0D);
        assertThat(service.resolve("quota_usage", 1.0D, context).effectiveWeight()).isEqualTo(1.0D);
        assertThat(stored).isEmpty();
    }

    @Test
    void appliesDeterministicCanaryBoundaryAndDisableOverride() {
        int bucket = service.canaryBucketFor(context);
        assertThat(service.canaryBucket(context)).isEqualTo(bucket);

        int applyPercent = bucket / 100 + 1;
        service.upsert("model_cost", new SchedulingRuleSpec(1.0D, 7.0D, applyPercent, true, null));
        ResolvedScoringRule applied = service.resolve("model_cost", 1.5D, context);
        assertThat(applied.canaryApplied()).isTrue();
        assertThat(applied.effectiveWeight()).isEqualTo(7.0D);

        int baselinePercent = bucket / 100;
        service.upsert("model_cost", new SchedulingRuleSpec(1.0D, 7.0D, baselinePercent, true, null));
        ResolvedScoringRule baseline = service.resolve("model_cost", 1.5D, context);
        assertThat(baseline.canaryApplied()).isFalse();
        assertThat(baseline.effectiveWeight()).isEqualTo(1.0D);

        service.upsert("model_cost", new SchedulingRuleSpec(1.0D, 7.0D, 100, false, null));
        ResolvedScoringRule disabled = service.resolve("model_cost", 1.5D, context);
        assertThat(disabled.enabled()).isFalse();
        assertThat(disabled.canaryApplied()).isFalse();
        assertThat(disabled.effectiveWeight()).isZero();
    }

    @Test
    void freshReadBypassesLocalCache() {
        assertThat(service.getFresh("health").overridden()).isFalse();
        service.upsert("health", new SchedulingRuleSpec(3.0D, 4.0D, 0, true, "fresh"));

        assertThat(service.getFresh("health").baseWeight()).isEqualTo(3.0D);
        assertThat(service.getFresh("health").description()).isEqualTo("fresh");
    }

    @Test
    void rejectsUnknownRuleAndInvalidWeights() {
        assertThatThrownBy(() -> service.get("missing-rule"))
                .isInstanceOf(ApiException.class)
                .satisfies(error -> assertThat(((ApiException) error).getStatus().value()).isEqualTo(404));
        assertThatThrownBy(() -> service.upsert("health",
                new SchedulingRuleSpec(null, null, 0, true, null)))
                .isInstanceOf(ApiException.class)
                .satisfies(error -> assertThat(((ApiException) error).getStatus().value()).isEqualTo(400));
        assertThatThrownBy(() -> service.upsert("health",
                new SchedulingRuleSpec(101.0D, null, 0, true, null)))
                .isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> service.upsert("health",
                new SchedulingRuleSpec(1.0D, Double.NaN, 0, true, null)))
                .isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> service.upsert("health",
                new SchedulingRuleSpec(1.0D, 2.0D, 101, true, null)))
                .isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> service.upsert("health",
                new SchedulingRuleSpec(1.0D, 2.0D, 10, true, "x".repeat(256))))
                .isInstanceOf(ApiException.class);
    }
}