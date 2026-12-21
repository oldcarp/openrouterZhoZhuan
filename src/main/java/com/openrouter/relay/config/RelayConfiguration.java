package com.openrouter.relay.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.openrouter.relay.adapter.ProviderAdapter;
import com.openrouter.relay.adapter.TrafficRecordingProviderAdapter;
import com.openrouter.relay.adapter.impl.OpenRouterAdapter;
import com.openrouter.relay.api.interceptor.JdbcSlidingWindowRateLimitStrategy;
import com.openrouter.relay.api.interceptor.RateLimitInterceptor;
import com.openrouter.relay.auth.ApiKeyRepository;
import com.openrouter.relay.auth.AuthService;
import com.openrouter.relay.auth.UserRepository;
import com.openrouter.relay.auth.filter.ApiKeyInterceptor;
import com.openrouter.relay.calibration.CalibrationExperimentObservationService;
import com.openrouter.relay.coordination.DistributedJobGuard;
import com.openrouter.relay.coordination.JdbcLeaseLockManager;
import com.openrouter.relay.coordination.LeaseLockManager;
import com.openrouter.relay.metrics.RelayMetrics;
import com.openrouter.relay.policy.PolicyService;
import com.openrouter.relay.model.ArchivedSessionRepository;
import com.openrouter.relay.model.ContextTrimmer;
import com.openrouter.relay.model.ModelRegistry;
import com.openrouter.relay.model.ModelRepository;
import com.openrouter.relay.model.SessionRepository;
import com.openrouter.relay.quota.QuotaLedger;
import com.openrouter.relay.quota.ledger.QuotaUsageRepository;
import com.openrouter.relay.quota.ledger.SqliteQuotaLedger;
import com.openrouter.relay.refresh.ModelSnapshotRefresher;
import com.openrouter.relay.refresh.ModelSnapshotStore;
import com.openrouter.relay.router.ModelRouter;
import com.openrouter.relay.router.strategy.AutoModelRouterStrategy;
import com.openrouter.relay.scheduler.ModelScheduler;
import com.openrouter.relay.scheduler.UpstreamRequestGate;
import com.openrouter.relay.scheduler.fallback.ModelSwitchOrchestrator;
import com.openrouter.relay.scheduler.fallback.SwitchRecordRepository;
import com.openrouter.relay.scheduler.fallback.SwitchRecorder;
import com.openrouter.relay.scheduler.rule.SchedulingRuleService;
import com.openrouter.relay.scheduler.strategy.QuotaHealthSchedulerStrategy;
import com.openrouter.relay.scheduler.stream.StreamModelSwitchOrchestrator;
import com.openrouter.relay.session.SessionConversationManager;
import com.openrouter.relay.traffic.ModelTrafficStatsService;
import com.openrouter.relay.session.SessionStore;
import com.openrouter.relay.session.store.SqliteSessionStore;
import okhttp3.OkHttpClient;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;

@Configuration
@EnableScheduling
@EnableConfigurationProperties(RelayProperties.class)
public class RelayConfiguration implements WebMvcConfigurer {

    private final RelayProperties properties;
    private final ObjectProvider<ApiKeyInterceptor> apiKeyInterceptorProvider;
    private final ObjectProvider<RateLimitInterceptor> rateLimitInterceptorProvider;

    public RelayConfiguration(RelayProperties properties,
                              ObjectProvider<ApiKeyInterceptor> apiKeyInterceptorProvider,
                              ObjectProvider<RateLimitInterceptor> rateLimitInterceptorProvider) {
        this.properties = properties;
        this.apiKeyInterceptorProvider = apiKeyInterceptorProvider;
        this.rateLimitInterceptorProvider = rateLimitInterceptorProvider;
    }

    @Bean
    public ObjectMapper relayObjectMapper() {
        return JsonSupport.createObjectMapper();
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    public OkHttpClient relayHttpClient() {
        return new OkHttpClient.Builder()
                .connectTimeout(Duration.ofMillis(properties.getUpstream().getConnectTimeoutMillis()))
                .readTimeout(Duration.ofMillis(properties.getUpstream().getReadTimeoutMillis()))
                .retryOnConnectionFailure(true)
                .build();
    }

    @Bean
    public ProviderAdapter providerAdapter(OkHttpClient httpClient,
                                           ObjectMapper objectMapper,
                                           ModelTrafficStatsService trafficStatsService,
                                           CalibrationExperimentObservationService experimentObservationService) {
        OpenRouterAdapter adapter = new OpenRouterAdapter(httpClient, objectMapper, properties.getUpstream());
        return new TrafficRecordingProviderAdapter(adapter, trafficStatsService, experimentObservationService);
    }

    @Bean
    public ModelRegistry modelRegistry(ModelRepository modelRepository) {
        return new ModelRegistry(modelRepository);
    }

    @Bean
    public AuthService authService(UserRepository userRepository,
                                   ApiKeyRepository apiKeyRepository,
                                   PasswordEncoder passwordEncoder) {
        return new AuthService(userRepository, apiKeyRepository, passwordEncoder,
                properties.getAuth().getAdminUsername());
    }

    @Bean
    public ApiKeyInterceptor apiKeyInterceptor(AuthService authService) {
        return new ApiKeyInterceptor(authService, properties);
    }

    @Bean
    public JdbcLeaseLockManager leaseLockManager(JdbcTemplate jdbcTemplate) {
        return new JdbcLeaseLockManager(jdbcTemplate, properties.getCoordination().getInstanceId());
    }

    @Bean
    public DistributedJobGuard distributedJobGuard(LeaseLockManager leaseLockManager) {
        return new DistributedJobGuard(leaseLockManager, leaseDuration());
    }

    @Bean
    public JdbcSlidingWindowRateLimitStrategy rateLimitStrategy(JdbcTemplate jdbcTemplate,
                                                                  LeaseLockManager leaseLockManager) {
        return new JdbcSlidingWindowRateLimitStrategy(jdbcTemplate, leaseLockManager,
                leaseDuration(), Duration.ofMillis(properties.getCoordination().getRateLimitWaitMillis()));
    }

    @Bean
    public RateLimitInterceptor rateLimitInterceptor(RelayMetrics metrics,
                                                       JdbcSlidingWindowRateLimitStrategy rateLimitStrategy) {
        return new RateLimitInterceptor(properties, metrics, rateLimitStrategy, rateLimitStrategy);
    }

    @Bean
    public SessionStore sessionStore(SessionRepository sessionRepository,
                                     ArchivedSessionRepository archivedSessionRepository) {
        return new SqliteSessionStore(sessionRepository, archivedSessionRepository,
                relayObjectMapper(), properties.getSession().getRetentionDays());
    }

    @Bean
    public SessionConversationManager sessionConversationManager(SessionStore sessionStore,
                                                                   LeaseLockManager leaseLockManager) {
        return new SessionConversationManager(sessionStore, leaseLockManager, leaseDuration(),
                Duration.ofMillis(properties.getCoordination().getSessionWaitMillis()));
    }

    @Bean
    public QuotaLedger quotaLedger(QuotaUsageRepository quotaUsageRepository,
                                   JdbcTemplate jdbcTemplate,
                                   PolicyService policyService) {
        return new SqliteQuotaLedger(quotaUsageRepository, jdbcTemplate,
                properties.getQuota().getDefaultDailyTokenLimit(),
                properties.getQuota().getDefaultRequestWindowLimit(),
                policyService);
    }

    @Bean
    public ModelRouter modelRouter(ModelRegistry registry) {
        return new ModelRouter(new AutoModelRouterStrategy(), registry);
    }

    @Bean
    public UpstreamRequestGate upstreamRequestGate(RelayMetrics metrics, LeaseLockManager leaseLockManager) {
        return new UpstreamRequestGate(properties.getUpstreamConcurrency().getMaxRequests(),
                metrics, leaseLockManager, leaseDuration(),
                Duration.ofMillis(properties.getCoordination().getUpstreamWaitMillis()));
    }

    @Bean
    public QuotaHealthSchedulerStrategy schedulerStrategy(SchedulingRuleService schedulingRuleService) {
        return new QuotaHealthSchedulerStrategy(schedulingRuleService.scoringRules(), schedulingRuleService);
    }

    @Bean
    public ModelScheduler modelScheduler(ModelRegistry registry,
                                         QuotaLedger quotaLedger,
                                         PolicyService policyService,
                                         QuotaHealthSchedulerStrategy schedulerStrategy) {
        return new ModelScheduler(schedulerStrategy, registry, quotaLedger, policyService);
    }

    @Bean
    public SwitchRecorder switchRecorder(SwitchRecordRepository switchRecordRepository) {
        return new SwitchRecorder(switchRecordRepository);
    }

    @Bean
    public ModelSwitchOrchestrator modelSwitchOrchestrator(ProviderAdapter providerAdapter,
                                                            ModelRegistry modelRegistry,
                                                            RelayMetrics metrics,
                                                            SwitchRecorder switchRecorder) {
        return new ModelSwitchOrchestrator(providerAdapter, modelRegistry, metrics, switchRecorder, metrics,
                new ContextTrimmer(), properties.getSession().getMaxMessages(), properties.getContext().getRecentMessages());
    }

    @Bean
    public StreamModelSwitchOrchestrator streamModelSwitchOrchestrator(ProviderAdapter providerAdapter,
                                                                        ModelRegistry modelRegistry,
                                                                        RelayMetrics metrics,
                                                                        SwitchRecorder switchRecorder,
                                                                        ObjectMapper objectMapper) {
        return new StreamModelSwitchOrchestrator(providerAdapter, modelRegistry, metrics,
                switchRecorder, objectMapper, new ContextTrimmer(),
                properties.getSession().getMaxMessages(), properties.getContext().getRecentMessages());
    }

    @Bean
    public ModelSnapshotStore modelSnapshotStore() {
        return new ModelSnapshotStore(Paths.get(properties.getStorage().getDataDirectory(),
                "model-snapshot.json"));
    }

    @Bean
    public ModelSnapshotRefresher modelSnapshotRefresher(OkHttpClient httpClient,
                                                         ObjectMapper objectMapper,
                                                         ModelRegistry modelRegistry,
                                                         ModelSnapshotStore snapshotStore,
                                                         DistributedJobGuard jobGuard) {
        return new ModelSnapshotRefresher(httpClient, objectMapper, modelRegistry, snapshotStore,
                properties.getUpstream().getBaseUrl(), properties.getUpstream().getApiKey(),
                properties.getRefresh().isEnabled(), jobGuard);
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(apiKeyInterceptorProvider.getObject())
                .addPathPatterns("/v1/**", "/api/**", "/v1beta/**", "/openai/**")
                .excludePathPatterns("/v1/auth/register", "/v1/auth/login");
        registry.addInterceptor(rateLimitInterceptorProvider.getObject())
                .addPathPatterns("/v1/**", "/api/**", "/v1beta/**", "/openai/**");
    }

    private Duration leaseDuration() {
        return Duration.ofMillis(properties.getCoordination().getLeaseMillis());
    }
}
