package com.openrouter.relay.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.openrouter.relay.adapter.ProviderAdapter;
import com.openrouter.relay.adapter.impl.OpenRouterAdapter;
import com.openrouter.relay.auth.ApiKeyRepository;
import com.openrouter.relay.auth.AuthService;
import com.openrouter.relay.auth.UserRepository;
import com.openrouter.relay.auth.filter.ApiKeyInterceptor;
import com.openrouter.relay.api.interceptor.RateLimitInterceptor;
import com.openrouter.relay.metrics.RelayMetrics;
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
import com.openrouter.relay.scheduler.strategy.QuotaHealthSchedulerStrategy;
import com.openrouter.relay.scheduler.stream.StreamModelSwitchOrchestrator;
import com.openrouter.relay.session.SessionStore;
import com.openrouter.relay.session.store.SqliteSessionStore;
import okhttp3.OkHttpClient;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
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
    public ProviderAdapter providerAdapter(OkHttpClient httpClient, ObjectMapper objectMapper) {
        return new OpenRouterAdapter(httpClient, objectMapper, properties.getUpstream());
    }

    @Bean
    public ModelRegistry modelRegistry(ModelRepository modelRepository) {
        return new ModelRegistry(modelRepository);
    }

    @Bean
    public AuthService authService(UserRepository userRepository,
                                   ApiKeyRepository apiKeyRepository,
                                   PasswordEncoder passwordEncoder) {
        return new AuthService(userRepository, apiKeyRepository, passwordEncoder);
    }

    @Bean
    public ApiKeyInterceptor apiKeyInterceptor(AuthService authService) {
        return new ApiKeyInterceptor(authService);
    }

    @Bean
    public RateLimitInterceptor rateLimitInterceptor(RelayMetrics metrics) {
        return new RateLimitInterceptor(properties, metrics);
    }

    @Bean
    public SessionStore sessionStore(SessionRepository sessionRepository,
                                     ArchivedSessionRepository archivedSessionRepository) {
        return new SqliteSessionStore(sessionRepository, archivedSessionRepository,
                relayObjectMapper(), properties.getSession().getRetentionDays());
    }

    @Bean
    public QuotaLedger quotaLedger(QuotaUsageRepository quotaUsageRepository) {
        return new SqliteQuotaLedger(quotaUsageRepository);
    }

    @Bean
    public ModelRouter modelRouter(ModelRegistry registry) {
        return new ModelRouter(new AutoModelRouterStrategy(), registry);
    }

    @Bean
    public UpstreamRequestGate upstreamRequestGate(RelayMetrics metrics) {
        return new UpstreamRequestGate(properties.getUpstreamConcurrency().getMaxRequests(), metrics.registry());
    }

    @Bean
    public ModelScheduler modelScheduler(ModelRegistry registry, QuotaLedger quotaLedger) {
        return new ModelScheduler(new QuotaHealthSchedulerStrategy(), registry, quotaLedger);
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
        return new ModelSnapshotStore(Paths.get("data", "model-snapshot.json"));
    }

    @Bean
    public ModelSnapshotRefresher modelSnapshotRefresher(OkHttpClient httpClient,
                                                         ObjectMapper objectMapper,
                                                         ModelRegistry modelRegistry,
                                                         ModelSnapshotStore snapshotStore) {
        return new ModelSnapshotRefresher(httpClient, objectMapper, modelRegistry, snapshotStore,
                properties.getUpstream().getBaseUrl(), properties.getUpstream().getApiKey(), true);
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(apiKeyInterceptorProvider.getObject())
                .addPathPatterns("/v1/**")
                .excludePathPatterns("/v1/auth/register", "/v1/auth/login");
        registry.addInterceptor(rateLimitInterceptorProvider.getObject())
                .addPathPatterns("/v1/**");
    }
}
