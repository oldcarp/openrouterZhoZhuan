package com.openrouter.relay.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

@Getter
@Setter
@ConfigurationProperties(prefix = "relay")
public class RelayProperties {
    private final Upstream upstream = new Upstream();
    private final RateLimit rateLimit = new RateLimit();
    private final Session session = new Session();
    private final Persistence persistence = new Persistence();
    private final UpstreamConcurrency upstreamConcurrency = new UpstreamConcurrency();
    private final Stream stream = new Stream();
    private final Context context = new Context();

    @Getter
    @Setter
    public static class Upstream {
        private String baseUrl = "https://openrouter.ai/api/v1";
        private String apiKey = "";
        private int connectTimeoutMillis = 5_000;
        private int readTimeoutMillis = 300_000;
        private int maxRetries = 2;
    }

    @Getter
    @Setter
    public static class RateLimit {
        private int globalRpm = 500;
        private int ipRpm = 20;
        private int queueCapacity = 100;
    }

    @Getter
    @Setter
    public static class Persistence {
        private boolean sessions = true;
        private boolean quota = true;
    }

    @Getter
    @Setter
    public static class UpstreamConcurrency {
        private int maxRequests = 4;
    }

    @Getter
    @Setter
    public static class Stream {
        private long timeoutMillis = 300_000L;
    }

    @Getter
    @Setter
    public static class Context {
        private int recentMessages = 10;
    }

    @Getter
    @Setter
    public static class Session {
        private int maxMessages = 40;
        private int retentionDays = 30;
        private int archiveAfterDays = 7;
        private int archiveBatchSize = 200;
    }
}
