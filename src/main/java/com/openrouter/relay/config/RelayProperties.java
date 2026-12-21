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
    private final Coordination coordination = new Coordination();
    private final Quota quota = new Quota();
    private final Refresh refresh = new Refresh();
    private final Auth auth = new Auth();
    private final Policy policy = new Policy();
    private final Scheduling scheduling = new Scheduling();
    private final Alert alert = new Alert();
    private final Traffic traffic = new Traffic();
    private final Capacity capacity = new Capacity();
    private final Governance governance = new Governance();
    private final Calibration calibration = new Calibration();
    private final Storage storage = new Storage();
    private final Compat compat = new Compat();

    @Getter
    @Setter
    public static class Storage {
        private String dataDirectory = "data";
    }

    @Getter
    @Setter
    public static class Compat {
        private String localToken = "";
        private String localUsername = "local-compat";
        private boolean anonymousLoopback = false;
        private boolean autoRouteUnknownModels = true;
    }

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

    @Getter
    @Setter
    public static class Refresh {
        private boolean enabled = true;
    }

    @Getter
    @Setter
    public static class Auth {
        private String adminUsername = "";
    }

    @Getter
    @Setter
    public static class Policy {
        private long cacheSeconds = 15L;
        private int defaultSchedulingPriority = 0;
        private double defaultSchedulingWeight = 1.0D;
    }

    @Getter
    @Setter
    public static class Scheduling {
        private long ruleCacheSeconds = 15L;
    }

    @Getter
    @Setter
    public static class Traffic {
        private int windowDays = 7;
        private long cacheSeconds = 30L;
        private int minSamples = 20;
        private long latencyTargetMillis = 5_000L;
    }

    @Getter
    @Setter
    public static class Capacity {
        private int targetTokensPerRequest = 8_000;
        private int maxRecommendedConcurrency = 8;
        private int forecastDefaultHorizonDays = 7;
        private int forecastMaxHorizonDays = 30;
        private int hourlyHistoryDefaultDays = 7;
        private int hourlyHistoryMaxDays = 30;
        private int hourlyForecastDefaultHorizonHours = 24;
        private int hourlyForecastMaxHorizonHours = 168;
        private int hourlyForecastCalibrationMinSamples = 12;
        private double hourlyForecastMaxZ = 6.0D;
    }
    @Getter
    @Setter
    public static class Governance {
        private boolean enabled = true;
        private long cleanupIntervalMillis = 86_400_000L;
        private long initialDelayMillis = 120_000L;
        private int snapshotRetentionDays = 180;
        private final Snapshot snapshot = new Snapshot();
        private final Archive archive = new Archive();
        private int auditRetentionDays = 365;
        private int switchRetentionDays = 180;
        private int trafficRetentionDays = 90;
        private int trafficBreakdownRetentionDays = 90;
        private int trafficHourlyRetentionDays = 30;
        private int quotaRetentionDays = 180;
        private int operationEventRetentionDays = 90;
        private int operationMetricsRetentionDays = 365;
        private int archivedSessionRetentionDays = 90;
        private int batchSize = 500;
        private int maxBatches = 1_000;

        @Getter
        @Setter
        public static class Snapshot {
            private boolean enabled = true;
            private long intervalMillis = 86_400_000L;
            private long initialDelayMillis = 300_000L;
            private int windowDays = 14;
            private int horizonDays = 7;
            private int hourlyDays = 7;
            private int hourlyHorizonHours = 24;
        }

        @Getter
        @Setter
        public static class Archive {
            private String mode = "local";
            private String localDirectory = "data/governance-snapshots";
            private String s3Endpoint = "";
            private String s3Region = "us-east-1";
            private String s3Bucket = "";
            private String s3Prefix = "governance/snapshots";
            private String s3AccessKey = "";
            private String s3SecretKey = "";
            private String s3SessionToken = "";
            private boolean s3PathStyle = true;
            private long timeoutMillis = 10_000L;
            private int lifecycleRetentionDays = 365;
            private String s3LifecycleRuleId = "openrouter-relay-archive-lifecycle";
            private boolean verificationEnabled = true;
            private long verificationIntervalMillis = 86_400_000L;
            private long verificationInitialDelayMillis = 300_000L;
            private int verificationBatchSize = 20;
            private boolean restoreVerificationEnabled = true;
        }
    }
    @Getter
    @Setter
    public static class Calibration {
        private final Experiment experiment = new Experiment();

        @Getter
        @Setter
        public static class Experiment {
            private boolean enabled = true;
            private long evaluationIntervalMillis = 60_000L;
            private long initialDelayMillis = 30_000L;
            private int defaultDurationMinutes = 60;
            private int maxDurationMinutes = 1_440;
            private int defaultCanaryPercent = 10;
            private int maxCanaryPercent = 25;
            private int maxPlanLeadDays = 30;
            private int defaultMinSamples = 100;
            private int minSamplesFloor = 5;
            private boolean defaultStopOnActiveAlert = true;
            private boolean defaultStopWhenMinSamplesReached = false;
            private double maxFailureRateIncrease = 0.05D;
            private double maxRateLimitRateIncrease = 0.03D;
            private double maxAbsoluteFailureRate = 0.20D;
            private double maxAbsoluteRateLimitRate = 0.10D;
            private double maxLatencyIncreaseRatio = 1.50D;
        }
    }

    @Getter
    @Setter
    public static class Alert {
        private boolean enabled = true;
        private long evaluationIntervalMillis = 60_000L;
        private long windowMillis = 300_000L;
        private long initialDelayMillis = 30_000L;
        private int minimumSamples = 5;
        private double queueRejectionRate = 0.05D;
        private double entryRateLimitRate = 0.10D;
        private double upstream429Rate = 0.05D;
        private double switchRate = 0.50D;
        private double upstreamErrorRate = 0.05D;
    }

    @Getter
    @Setter
    public static class Quota {
        private int defaultDailyTokenLimit = 1_000_000_000;
        private int defaultRequestWindowLimit = 0;
    }

    @Getter
    @Setter
    public static class Coordination {
        private String instanceId = "";
        private long leaseMillis = 30_000L;
        private long sessionWaitMillis = 120_000L;
        private long rateLimitWaitMillis = 1_000L;
        private long upstreamWaitMillis = 200L;
    }
}
