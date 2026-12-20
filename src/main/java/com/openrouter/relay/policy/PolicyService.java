package com.openrouter.relay.policy;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.openrouter.relay.auth.ApiKeyRepository;
import com.openrouter.relay.auth.UserRepository;
import com.openrouter.relay.config.RelayProperties;
import com.openrouter.relay.exception.ApiException;
import com.openrouter.relay.model.ApiKeyEntity;
import com.openrouter.relay.model.UserEntity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

@Service
public class PolicyService implements PolicyResolver {

    private static final String DEFAULT_SCOPE_ID = "*";
    private static final String DEFAULT_TENANT = "default";
    private static final Pattern SAFE_SCOPE_ID = Pattern.compile("[A-Za-z0-9._:@-]+");

    private final RelayPolicyRepository policyRepository;
    private final ApiKeyRepository apiKeyRepository;
    private final UserRepository userRepository;
    private final RelayProperties properties;
    private final Cache<String, EffectivePolicy> cache;

    public PolicyService(RelayPolicyRepository policyRepository,
                         ApiKeyRepository apiKeyRepository,
                         UserRepository userRepository,
                         RelayProperties properties) {
        this.policyRepository = policyRepository;
        this.apiKeyRepository = apiKeyRepository;
        this.userRepository = userRepository;
        this.properties = properties;
        long cacheSeconds = Math.max(0L, properties.getPolicy().getCacheSeconds());
        this.cache = Caffeine.newBuilder()
                .maximumSize(10_000)
                .expireAfterWrite(Duration.ofSeconds(cacheSeconds))
                .build();
    }

    @Override
    public EffectivePolicy resolveForApiKey(String apiKeyId) {
        if (apiKeyId == null || apiKeyId.isBlank()) {
            return defaults();
        }
        return cache.get(apiKeyId, this::loadEffectivePolicy);
    }

    @Transactional(readOnly = true)
    public EffectivePolicy effectivePolicyForAdmin(String apiKeyId) {
        if (!apiKeyRepository.existsById(apiKeyId)) {
            throw ApiException.notFound("API Key 不存在");
        }
        cache.invalidate(apiKeyId);
        return resolveForApiKey(apiKeyId);
    }

    public Optional<RelayPolicyEntity> find(PolicyScope scopeType, String scopeId) {
        return policyRepository.findByScopeTypeAndScopeId(scopeType, normalizeScopeId(scopeType, scopeId));
    }

    public List<RelayPolicyEntity> list() {
        return policyRepository.findAllByOrderByScopeTypeAscScopeIdAsc();
    }

    @Transactional
    public RelayPolicyEntity upsert(PolicyScope scopeType, String rawScopeId, PolicySpec spec) {
        if (scopeType == null) {
            throw ApiException.badRequest("scopeType 不能为空");
        }
        String scopeId = normalizeScopeId(scopeType, rawScopeId);
        validateSpec(spec);
        LocalDateTime now = LocalDateTime.now();
        RelayPolicyEntity entity = policyRepository.findByScopeTypeAndScopeId(scopeType, scopeId)
                .orElseGet(() -> {
                    RelayPolicyEntity created = new RelayPolicyEntity();
                    created.setId(scopeType.name() + ":" + scopeId);
                    created.setScopeType(scopeType);
                    created.setScopeId(scopeId);
                    created.setCreatedAt(now);
                    created.setEnabled(true);
                    return created;
                });
        entity.setDailyTokenLimit(spec.dailyTokenLimit());
        entity.setRequestWindowLimit(spec.requestWindowLimit());
        entity.setSchedulingPriorityLimit(spec.schedulingPriorityLimit());
        entity.setSchedulingWeight(spec.schedulingWeight());
        if (spec.enabled() != null) {
            entity.setEnabled(spec.enabled());
        }
        entity.setUpdatedAt(now);
        RelayPolicyEntity saved = policyRepository.save(entity);
        cache.invalidateAll();
        return saved;
    }

    @Transactional
    public RelayPolicyEntity updateQuotaLimits(String apiKeyId, Integer dailyTokenLimit, Integer requestWindowLimit) {
        if (dailyTokenLimit == null && requestWindowLimit == null) {
            throw ApiException.badRequest("dailyTokenLimit 和 requestWindowLimit 至少提供一个");
        }
        if (dailyTokenLimit != null && dailyTokenLimit < 0) {
            throw ApiException.badRequest("dailyTokenLimit 不能小于 0");
        }
        if (requestWindowLimit != null && requestWindowLimit < 0) {
            throw ApiException.badRequest("requestWindowLimit 不能小于 0");
        }
        LocalDateTime now = LocalDateTime.now();
        RelayPolicyEntity entity = policyRepository.findByScopeTypeAndScopeId(PolicyScope.API_KEY, apiKeyId)
                .orElseGet(() -> {
                    RelayPolicyEntity created = new RelayPolicyEntity();
                    created.setId(PolicyScope.API_KEY.name() + ":" + apiKeyId);
                    created.setScopeType(PolicyScope.API_KEY);
                    created.setScopeId(apiKeyId);
                    created.setEnabled(true);
                    created.setCreatedAt(now);
                    return created;
                });
        if (dailyTokenLimit != null) {
            entity.setDailyTokenLimit(dailyTokenLimit);
        }
        if (requestWindowLimit != null) {
            entity.setRequestWindowLimit(requestWindowLimit);
        }
        entity.setUpdatedAt(now);
        RelayPolicyEntity saved = policyRepository.save(entity);
        cache.invalidateAll();
        return saved;
    }
    @Transactional
    public void delete(PolicyScope scopeType, String rawScopeId) {
        String scopeId = normalizeScopeId(scopeType, rawScopeId);
        RelayPolicyEntity entity = policyRepository.findByScopeTypeAndScopeId(scopeType, scopeId)
                .orElseThrow(() -> ApiException.notFound("策略不存在"));
        policyRepository.delete(entity);
        cache.invalidateAll();
    }

    @Transactional
    public UserEntity assignTenant(String userId, String rawTenantId) {
        String tenantId = normalizeTenant(rawTenantId);
        UserEntity user = userRepository.findById(userId)
                .orElseThrow(() -> ApiException.notFound("用户不存在"));
        user.setTenantId(tenantId);
        UserEntity saved = userRepository.save(user);
        cache.invalidateAll();
        return saved;
    }

    private EffectivePolicy loadEffectivePolicy(String apiKeyId) {
        EffectivePolicy effective = defaults();
        effective = apply(effective, findEntity(PolicyScope.DEFAULT, DEFAULT_SCOPE_ID));
        Optional<ApiKeyEntity> apiKey = apiKeyRepository.findById(apiKeyId);
        if (apiKey.isPresent()) {
            Optional<UserEntity> user = userRepository.findById(apiKey.get().getUserId());
            if (user.isPresent()) {
                String tenantId = normalizeTenantOrDefault(user.get().getTenantId());
                effective = apply(effective, findEntity(PolicyScope.TENANT, tenantId));
                effective = apply(effective, findEntity(PolicyScope.USER, user.get().getId()));
            }
        }
        effective = apply(effective, findEntity(PolicyScope.API_KEY, apiKeyId));
        return effective;
    }

    private RelayPolicyEntity findEntity(PolicyScope scopeType, String scopeId) {
        return policyRepository.findByScopeTypeAndScopeId(scopeType, scopeId).orElse(null);
    }

    private EffectivePolicy apply(EffectivePolicy base, RelayPolicyEntity override) {
        if (override == null || !override.isEnabled()) {
            return base;
        }
        int dailyLimit = override.getDailyTokenLimit() == null
                ? base.dailyTokenLimit() : Math.max(0, override.getDailyTokenLimit());
        int requestLimit = override.getRequestWindowLimit() == null
                ? base.requestWindowLimit() : Math.max(0, override.getRequestWindowLimit());
        int priorityLimit = override.getSchedulingPriorityLimit() == null
                ? base.schedulingPriorityLimit() : Math.min(99, Math.max(0, override.getSchedulingPriorityLimit()));
        double weight = override.getSchedulingWeight() == null
                ? base.schedulingWeight() : override.getSchedulingWeight();
        if (!Double.isFinite(weight) || weight <= 0.0D) {
            weight = base.schedulingWeight();
        }
        return new EffectivePolicy(dailyLimit, requestLimit, priorityLimit, weight);
    }

    private EffectivePolicy defaults() {
        return new EffectivePolicy(
                Math.max(0, properties.getQuota().getDefaultDailyTokenLimit()),
                Math.max(0, properties.getQuota().getDefaultRequestWindowLimit()),
                Math.min(99, Math.max(0, properties.getPolicy().getDefaultSchedulingPriority())),
                normalizedDefaultWeight());
    }

    private double normalizedDefaultWeight() {
        double weight = properties.getPolicy().getDefaultSchedulingWeight();
        return Double.isFinite(weight) && weight > 0.0D ? weight : 1.0D;
    }

    private String normalizeScopeId(PolicyScope scopeType, String rawScopeId) {
        if (scopeType == null) {
            throw ApiException.badRequest("scopeType 不能为空");
        }
        if (scopeType == PolicyScope.DEFAULT) {
            return DEFAULT_SCOPE_ID;
        }
        if (rawScopeId == null || rawScopeId.isBlank()) {
            throw ApiException.badRequest("scopeId 不能为空");
        }
        String scopeId = rawScopeId.trim();
        if (scopeId.length() > 128 || !SAFE_SCOPE_ID.matcher(scopeId).matches()) {
            throw ApiException.badRequest("scopeId 格式不合法");
        }
        return scopeId;
    }

    private String normalizeTenant(String rawTenantId) {
        if (rawTenantId == null || rawTenantId.isBlank()) {
            throw ApiException.badRequest("tenantId 不能为空");
        }
        String tenantId = rawTenantId.trim();
        if (tenantId.length() > 128 || !SAFE_SCOPE_ID.matcher(tenantId).matches()) {
            throw ApiException.badRequest("tenantId 格式不合法");
        }
        return tenantId;
    }

    private String normalizeTenantOrDefault(String rawTenantId) {
        return rawTenantId == null || rawTenantId.isBlank() ? DEFAULT_TENANT : rawTenantId;
    }

    private void validateSpec(PolicySpec spec) {
        if (spec == null) {
            throw ApiException.badRequest("策略内容不能为空");
        }
        if (spec.dailyTokenLimit() != null && spec.dailyTokenLimit() < 0) {
            throw ApiException.badRequest("dailyTokenLimit 不能小于 0");
        }
        if (spec.requestWindowLimit() != null && spec.requestWindowLimit() < 0) {
            throw ApiException.badRequest("requestWindowLimit 不能小于 0");
        }
        if (spec.schedulingPriorityLimit() != null
                && (spec.schedulingPriorityLimit() < 0 || spec.schedulingPriorityLimit() > 99)) {
            throw ApiException.badRequest("schedulingPriorityLimit 必须在 0 到 99 之间");
        }
        if (spec.schedulingWeight() != null
                && (!Double.isFinite(spec.schedulingWeight())
                || spec.schedulingWeight() < 0.1D || spec.schedulingWeight() > 100.0D)) {
            throw ApiException.badRequest("schedulingWeight 必须在 0.1 到 100.0 之间");
        }
    }
}