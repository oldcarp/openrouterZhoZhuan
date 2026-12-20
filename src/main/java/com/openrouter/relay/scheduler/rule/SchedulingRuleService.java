package com.openrouter.relay.scheduler.rule;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.openrouter.relay.config.RelayProperties;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.scheduler.strategy.CanaryBuckets;
import com.openrouter.relay.scheduler.strategy.DefaultSchedulingRules;
import com.openrouter.relay.scheduler.strategy.ModelScoringRule;
import com.openrouter.relay.scheduler.strategy.ResolvedScoringRule;
import com.openrouter.relay.scheduler.strategy.SchedulingContext;
import com.openrouter.relay.scheduler.strategy.SchedulingRuleResolver;
import com.openrouter.relay.traffic.ModelTrafficProfileProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@Service
public class SchedulingRuleService implements SchedulingRuleResolver {

    private static final int MAX_DESCRIPTION_LENGTH = 255;
    private static final double MAX_WEIGHT = 100.0D;

    private final SchedulingRuleRepository repository;
    private final Map<String, ModelScoringRule> canonicalRules;
    private final Cache<String, Map<String, SchedulingRuleEntity>> cache;
    private final boolean cacheEnabled;

    public SchedulingRuleService(SchedulingRuleRepository repository, RelayProperties properties) {
        this(repository, properties, DefaultSchedulingRules.create());
    }

    @Autowired
    public SchedulingRuleService(SchedulingRuleRepository repository,
                                 RelayProperties properties,
                                 ModelTrafficProfileProvider trafficProfileProvider) {
        this(repository, properties, DefaultSchedulingRules.create(trafficProfileProvider));
    }

    private SchedulingRuleService(SchedulingRuleRepository repository,
                                  RelayProperties properties,
                                  List<ModelScoringRule> defaultRules) {
        this.repository = repository;
        Map<String, ModelScoringRule> ordered = new LinkedHashMap<>();
        for (ModelScoringRule rule : defaultRules) {
            ordered.put(rule.name(), rule);
        }
        this.canonicalRules = Collections.unmodifiableMap(ordered);
        long cacheSeconds = Math.max(0L, properties.getScheduling().getRuleCacheSeconds());
        this.cacheEnabled = cacheSeconds > 0L;
        Caffeine<Object, Object> builder = Caffeine.newBuilder().maximumSize(1);
        if (cacheEnabled) {
            builder.expireAfterWrite(Duration.ofSeconds(cacheSeconds));
        }
        this.cache = builder.build();
    }

    public List<ModelScoringRule> scoringRules() {
        return List.copyOf(canonicalRules.values());
    }

    @Transactional(readOnly = true)
    public List<SchedulingRuleConfiguration> list() {
        Map<String, SchedulingRuleEntity> overrides = overrides();
        return canonicalRules.values().stream()
                .map(rule -> configuration(rule, overrides.get(rule.name())))
                .toList();
    }

    @Transactional(readOnly = true)
    public SchedulingRuleConfiguration get(String rawName) {
        ModelScoringRule rule = requireRule(rawName);
        return configuration(rule, overrides().get(rule.name()));
    }

    /**
     * 绕过本地缓存直读数据库，用于实验快照、漂移检测和回滚判断。
     */
    @Transactional(readOnly = true)
    public SchedulingRuleConfiguration getFresh(String rawName) {
        ModelScoringRule rule = requireRule(rawName);
        return configuration(rule, loadOverrides().get(rule.name()));
    }

    @Transactional
    public SchedulingRuleConfiguration upsert(String rawName, SchedulingRuleSpec spec) {
        ModelScoringRule rule = requireRule(rawName);
        validate(spec);
        LocalDateTime now = LocalDateTime.now();
        SchedulingRuleEntity entity = repository.findById(rule.name())
                .orElseGet(() -> {
                    SchedulingRuleEntity created = new SchedulingRuleEntity();
                    created.setName(rule.name());
                    created.setCreatedAt(now);
                    return created;
                });
        entity.setBaseWeight(spec.baseWeight());
        entity.setCanaryWeight(spec.canaryWeight());
        entity.setCanaryPercent(spec.canaryPercent() == null ? 0 : spec.canaryPercent());
        entity.setEnabled(spec.enabled() == null || spec.enabled());
        entity.setDescription(normalizeDescription(spec.description()));
        entity.setUpdatedAt(now);
        SchedulingRuleEntity saved = repository.save(entity);
        cache.invalidateAll();
        return configuration(rule, saved);
    }

    @Transactional
    public SchedulingRuleConfiguration reset(String rawName) {
        ModelScoringRule rule = requireRule(rawName);
        repository.findById(rule.name()).ifPresent(repository::delete);
        cache.invalidateAll();
        return configuration(rule, null);
    }

    @Override
    public ResolvedScoringRule resolve(String ruleName, double defaultWeight, SchedulingContext context) {
        String normalizedName = ruleName == null || ruleName.isBlank()
                ? "" : ruleName.trim().toLowerCase(Locale.ROOT);
        ModelScoringRule canonical = canonicalRules.get(normalizedName);
        double fallback = canonical == null
                ? sanitizeWeight(defaultWeight) : sanitizeWeight(canonical.weight());
        SchedulingRuleEntity override = normalizedOverride(ruleName);
        if (override == null) {
            return new ResolvedScoringRule(true, fallback, fallback, fallback, false);
        }
        boolean enabled = override.isEnabled();
        double baseWeight = sanitizeWeight(override.getBaseWeight(), fallback);
        double canaryWeight = override.getCanaryWeight() == null
                ? baseWeight : sanitizeWeight(override.getCanaryWeight(), baseWeight);
        int percent = Math.max(0, Math.min(100, override.getCanaryPercent()));
        int bucket = canaryBucket(context);
        boolean canaryApplied = enabled && percent > 0 && bucket < percent * 100;
        double effectiveWeight = !enabled ? 0.0D : canaryApplied ? canaryWeight : baseWeight;
        return new ResolvedScoringRule(enabled, baseWeight, canaryWeight, effectiveWeight, canaryApplied);
    }

    @Override
    public int canaryBucket(SchedulingContext context) {
        return CanaryBuckets.bucket(context);
    }

    public int canaryBucketFor(SchedulingContext context) {
        return canaryBucket(context);
    }

    private SchedulingRuleEntity normalizedOverride(String ruleName) {
        if (ruleName == null || ruleName.isBlank()) {
            return null;
        }
        return overrides().get(normalizeName(ruleName));
    }

    private Map<String, SchedulingRuleEntity> overrides() {
        if (!cacheEnabled) {
            return loadOverrides();
        }
        return cache.get("all", key -> loadOverrides());
    }

    private Map<String, SchedulingRuleEntity> loadOverrides() {
        Map<String, SchedulingRuleEntity> loaded = new LinkedHashMap<>();
        for (SchedulingRuleEntity entity : repository.findAll()) {
            loaded.put(entity.getName(), entity);
        }
        return Collections.unmodifiableMap(loaded);
    }

    private SchedulingRuleConfiguration configuration(ModelScoringRule rule, SchedulingRuleEntity override) {
        double defaultWeight = sanitizeWeight(rule.weight());
        if (override == null) {
            return new SchedulingRuleConfiguration(rule.name(), defaultWeight, defaultWeight,
                    null, 0, true, false, null, null, null);
        }
        return new SchedulingRuleConfiguration(rule.name(), defaultWeight,
                sanitizeWeight(override.getBaseWeight(), defaultWeight),
                override.getCanaryWeight(), override.getCanaryPercent(), override.isEnabled(), true,
                override.getDescription(), override.getCreatedAt(), override.getUpdatedAt());
    }

    private ModelScoringRule requireRule(String rawName) {
        String name = normalizeName(rawName);
        ModelScoringRule rule = canonicalRules.get(name);
        if (rule == null) {
            throw ApiException.notFound("调度规则不存在");
        }
        return rule;
    }

    private String normalizeName(String rawName) {
        if (rawName == null || rawName.isBlank()) {
            throw ApiException.badRequest("规则名称不能为空");
        }
        return rawName.trim().toLowerCase(Locale.ROOT);
    }

    private void validate(SchedulingRuleSpec spec) {
        if (spec == null) {
            throw ApiException.badRequest("规则配置不能为空");
        }
        if (spec.baseWeight() == null) {
            throw ApiException.badRequest("baseWeight 不能为空");
        }
        validateWeight("baseWeight", spec.baseWeight());
        if (spec.canaryWeight() != null) {
            validateWeight("canaryWeight", spec.canaryWeight());
        }
        if (spec.canaryPercent() != null && (spec.canaryPercent() < 0 || spec.canaryPercent() > 100)) {
            throw ApiException.badRequest("canaryPercent 必须在 0 到 100 之间");
        }
        if (spec.description() != null && spec.description().trim().length() > MAX_DESCRIPTION_LENGTH) {
            throw ApiException.badRequest("description 长度不能超过 255");
        }
    }

    private void validateWeight(String field, double value) {
        if (!Double.isFinite(value) || value < 0.0D || value > MAX_WEIGHT) {
            throw ApiException.badRequest(field + " 必须在 0 到 100 之间");
        }
    }

    private String normalizeDescription(String description) {
        if (description == null || description.isBlank()) {
            return null;
        }
        return description.trim();
    }

    private double sanitizeWeight(double weight) {
        return sanitizeWeight(weight, 0.0D);
    }

    private double sanitizeWeight(double weight, double fallback) {
        return Double.isFinite(weight) && weight >= 0.0D
                ? Math.min(MAX_WEIGHT, weight) : fallback;
    }
}