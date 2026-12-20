package com.openrouter.relay.traffic;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.openrouter.relay.config.RelayProperties;
import com.openrouter.relay.scheduler.strategy.SchedulingContext;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

@Slf4j
@Service
public class ModelTrafficStatsService implements ModelTrafficRecorder, ModelTrafficProfileProvider {

    private final ModelTrafficDailyRepository repository;
    private final ModelTrafficBreakdownDailyRepository breakdownRepository;
    private final ModelTrafficHourlyRepository hourlyRepository;
    private final JdbcTemplate jdbcTemplate;
    private final RelayProperties properties;
    private final Cache<Integer, Map<String, ModelTrafficProfile>> aggregateCache;
    private final Cache<String, Map<String, ModelTrafficProfile>> breakdownCache;
    private final boolean cacheEnabled;

    @Autowired
    public ModelTrafficStatsService(ModelTrafficDailyRepository repository,
                                    ModelTrafficBreakdownDailyRepository breakdownRepository,
                                    ModelTrafficHourlyRepository hourlyRepository,
                                    JdbcTemplate jdbcTemplate,
                                    RelayProperties properties) {
        this.repository = repository;
        this.breakdownRepository = breakdownRepository;
        this.hourlyRepository = hourlyRepository;
        this.jdbcTemplate = jdbcTemplate;
        this.properties = properties;
        long cacheSeconds = Math.max(0L, properties.getTraffic().getCacheSeconds());
        this.cacheEnabled = cacheSeconds > 0L;
        Caffeine<Object, Object> aggregateBuilder = Caffeine.newBuilder().maximumSize(16);
        Caffeine<Object, Object> breakdownBuilder = Caffeine.newBuilder().maximumSize(128);
        if (cacheEnabled) {
            aggregateBuilder.expireAfterWrite(Duration.ofSeconds(cacheSeconds));
            breakdownBuilder.expireAfterWrite(Duration.ofSeconds(cacheSeconds));
        }
        this.aggregateCache = aggregateBuilder.build();
        this.breakdownCache = breakdownBuilder.build();
    }

    public ModelTrafficStatsService(ModelTrafficDailyRepository repository,
                                    ModelTrafficBreakdownDailyRepository breakdownRepository,
                                    JdbcTemplate jdbcTemplate,
                                    RelayProperties properties) {
        this(repository, breakdownRepository, null, jdbcTemplate, properties);
    }

    public ModelTrafficStatsService(ModelTrafficDailyRepository repository,
                                    JdbcTemplate jdbcTemplate,
                                    RelayProperties properties) {
        this(repository, null, null, jdbcTemplate, properties);
    }

    public ModelTrafficStatsService(ModelTrafficDailyRepository repository,
                                    ModelTrafficBreakdownDailyRepository breakdownRepository,
                                    RelayProperties properties) {
        this(repository, breakdownRepository, null, null, properties);
    }

    public ModelTrafficStatsService(ModelTrafficDailyRepository repository,
                                    ModelTrafficBreakdownDailyRepository breakdownRepository,
                                    ModelTrafficHourlyRepository hourlyRepository,
                                    RelayProperties properties) {
        this(repository, breakdownRepository, hourlyRepository, null, properties);
    }

    public ModelTrafficStatsService(ModelTrafficDailyRepository repository, RelayProperties properties) {
        this(repository, null, null, null, properties);
    }

    @Override
    public void recordAttempt(String modelId, boolean success, long latencyMillis,
                              String errorCode, Integer upstreamStatus) {
        recordAttempt(modelId, success, latencyMillis, errorCode, upstreamStatus, "unknown", "STANDARD");
    }

    @Override
    public void recordAttempt(String modelId, boolean success, long latencyMillis,
                              String errorCode, Integer upstreamStatus, String pool, String requestType) {
        if (modelId == null || modelId.isBlank()) {
            return;
        }
        long safeLatency = Math.max(0L, latencyMillis);
        boolean rateLimited = (upstreamStatus != null && upstreamStatus == 429)
                || "rate_limited".equalsIgnoreCase(errorCode);
        boolean regionBlocked = (upstreamStatus != null && upstreamStatus == 403)
                && "region_blocked".equalsIgnoreCase(errorCode);
        boolean timeout = (upstreamStatus != null && (upstreamStatus == 408 || upstreamStatus == 504))
                || "timeout".equalsIgnoreCase(errorCode);
        LocalDate today = LocalDate.now();
        boolean changed = false;
        try {
            if (jdbcTemplate != null) {
                recordAggregateAtomically(modelId, today, success, safeLatency, rateLimited, regionBlocked, timeout);
            } else {
                recordAggregateWithRepository(modelId, today, success, safeLatency, rateLimited, regionBlocked, timeout);
            }
            changed = true;
        } catch (RuntimeException exception) {
            log.warn("failed to record aggregate model traffic, model={}", modelId, exception);
        }
        if (breakdownRepository != null) {
            try {
                String normalizedPool = normalizePool(pool);
                String normalizedType = normalizeRequestType(requestType);
                if (jdbcTemplate != null) {
                    recordBreakdownAtomically(modelId, normalizedPool, normalizedType, today,
                            success, safeLatency, rateLimited, regionBlocked, timeout);
                } else {
                    recordBreakdownWithRepository(modelId, normalizedPool, normalizedType, today,
                            success, safeLatency, rateLimited, regionBlocked, timeout);
                }
                changed = true;
            } catch (RuntimeException exception) {
                log.warn("failed to record breakdown model traffic, model={}", modelId, exception);
            }
        }
        if (hourlyRepository != null) {
            try {
                String normalizedPool = normalizePool(pool);
                String normalizedType = normalizeRequestType(requestType);
                LocalDateTime hourStart = LocalDateTime.now().truncatedTo(ChronoUnit.HOURS);
                if (jdbcTemplate != null) {
                    recordHourlyAtomically(modelId, normalizedPool, normalizedType, hourStart,
                            success, safeLatency, rateLimited, regionBlocked, timeout);
                } else {
                    recordHourlyWithRepository(modelId, normalizedPool, normalizedType, hourStart,
                            success, safeLatency, rateLimited, regionBlocked, timeout);
                }
                changed = true;
            } catch (RuntimeException exception) {
                log.warn("failed to record hourly model traffic, model={}", modelId, exception);
            }
        }
        if (changed) {
            aggregateCache.invalidateAll();
            breakdownCache.invalidateAll();
        }
    }

    @Override
    public ModelTrafficProfile profile(String modelId) {
        if (modelId == null || modelId.isBlank()) {
            return ModelTrafficProfile.EMPTY;
        }
        return profiles(properties.getTraffic().getWindowDays())
                .getOrDefault(modelId, ModelTrafficProfile.EMPTY);
    }

    @Override
    public double trafficScore(String modelId) {
        try {
            return score(profile(modelId));
        } catch (RuntimeException exception) {
            log.debug("failed to load model traffic profile, model={}", modelId, exception);
            return 0.5D;
        }
    }

    @Override
    public double trafficScore(String modelId, SchedulingContext context) {
        try {
            ModelTrafficProfile global = profile(modelId);
            double globalScore = score(global);
            if (context == null || context.pool() == null || context.pool().isBlank()) {
                return globalScore;
            }
            String pool = normalizePool(context.pool());
            String requestType = context.requestType() == null
                    ? "STANDARD" : context.requestType().name();
            ModelTrafficProfile specific = breakdownProfiles(
                    properties.getTraffic().getWindowDays(), pool, requestType)
                    .getOrDefault(modelId, ModelTrafficProfile.EMPTY);
            if (specific.attempts() == 0) {
                return globalScore;
            }
            int minSamples = Math.max(1, properties.getTraffic().getMinSamples());
            double weight = Math.min(1.0D, (double) specific.attempts() / minSamples);
            return score(specific) * weight + globalScore * (1.0D - weight);
        } catch (RuntimeException exception) {
            log.debug("failed to load contextual traffic profile, model={}", modelId, exception);
            return 0.5D;
        }
    }

    public double score(ModelTrafficProfile profile) {
        if (profile == null || profile.attempts() == 0) {
            return 0.5D;
        }
        int minSamples = Math.max(1, properties.getTraffic().getMinSamples());
        long latencyTarget = Math.max(1L, properties.getTraffic().getLatencyTargetMillis());
        double confidence = Math.min(1.0D, (double) profile.attempts() / minSamples);
        double latencyPenalty = Math.min(1.0D, profile.averageLatencyMillis() / latencyTarget);
        double empirical = clamp(
                profile.failureRate() * 0.45D
                        + profile.rateLimitedRate() * 0.25D
                        + profile.regionBlockedRate() * 0.15D
                        + profile.timeoutRate() * 0.15D
                        + latencyPenalty * 0.20D
        );
        return 0.5D * (1.0D - confidence) + empirical * confidence;
    }

    public Map<String, ModelTrafficProfile> profiles(int requestedDays) {
        int days = normalizeDays(requestedDays);
        if (!cacheEnabled) {
            return loadProfiles(days);
        }
        return aggregateCache.get(days, this::loadProfiles);
    }

    public Map<String, ModelTrafficProfile> breakdownProfiles(int requestedDays,
                                                               String rawPool,
                                                               String rawRequestType) {
        if (breakdownRepository == null) {
            return Map.of();
        }
        int days = normalizeDays(requestedDays);
        String pool = normalizePool(rawPool);
        String requestType = normalizeRequestType(rawRequestType);
        String key = days + "|" + pool + "|" + requestType;
        if (!cacheEnabled) {
            return loadBreakdownProfiles(days, pool, requestType);
        }
        return breakdownCache.get(key, ignored -> loadBreakdownProfiles(days, pool, requestType));
    }

    public List<DailyTrafficPoint> dailyTraffic(int requestedDays) {
        int days = normalizeDays(requestedDays);
        LocalDate from = LocalDate.now().minusDays(days - 1L);
        Map<LocalDate, DailyTrafficPoint> byDate = new TreeMap<>();
        for (ModelTrafficDailyEntity row : repository.findByDateGreaterThanEqual(from)) {
            DailyTrafficPoint point = new DailyTrafficPoint(row.getDate(), row.getAttempts(), row.getSuccesses(),
                    row.getFailures(), row.getRateLimited(), row.getRegionBlocked(), row.getTimeouts(),
                    row.getTotalLatencyMillis());
            byDate.merge(row.getDate(), point, DailyTrafficPoint::plus);
        }
        return new ArrayList<>(byDate.values());
    }

    public List<HourlyTrafficPoint> hourlyTraffic(int requestedDays) {
        if (hourlyRepository == null) {
            return List.of();
        }
        int days = normalizeDays(requestedDays);
        LocalDateTime from = LocalDate.now().minusDays(days - 1L).atStartOfDay();
        if (jdbcTemplate != null) {
            return jdbcTemplate.query(
                    "SELECT hour_start, SUM(attempts), SUM(successes), SUM(failures), SUM(rate_limited), "
                            + "SUM(region_blocked), SUM(timeouts), SUM(total_latency_millis) "
                            + "FROM model_traffic_hourly WHERE hour_start >= ? "
                            + "GROUP BY hour_start ORDER BY hour_start",
                    (rs, rowNum) -> new HourlyTrafficPoint(
                            toLocalDateTime(rs.getObject(1)), rs.getLong(2), rs.getLong(3),
                            rs.getLong(4), rs.getLong(5), rs.getLong(6), rs.getLong(7), rs.getLong(8)),
                    Timestamp.valueOf(from));
        }
        Map<LocalDateTime, HourlyTrafficPoint> byHour = new TreeMap<>();
        for (ModelTrafficHourlyEntity row : hourlyRepository
                .findByHourStartGreaterThanEqualOrderByHourStartAsc(from)) {
            LocalDateTime hour = row.getHourStart().truncatedTo(ChronoUnit.HOURS);
            HourlyTrafficPoint point = new HourlyTrafficPoint(hour, row.getAttempts(), row.getSuccesses(),
                    row.getFailures(), row.getRateLimited(), row.getRegionBlocked(), row.getTimeouts(),
                    row.getTotalLatencyMillis());
            byHour.merge(hour, point, HourlyTrafficPoint::plus);
        }
        return new ArrayList<>(byHour.values());
    }

    public List<TrafficBreakdownSummary> breakdownSummaries(int requestedDays) {
        if (breakdownRepository == null) {
            return List.of();
        }
        int days = normalizeDays(requestedDays);
        LocalDate from = LocalDate.now().minusDays(days - 1L);
        Map<String, BreakdownAccumulator> grouped = new LinkedHashMap<>();
        for (ModelTrafficBreakdownDailyEntity row : breakdownRepository.findByDateGreaterThanEqual(from)) {
            String key = row.getPool() + "|" + row.getRequestType();
            grouped.computeIfAbsent(key, ignored -> new BreakdownAccumulator(row.getPool(), row.getRequestType()))
                    .add(row);
        }
        List<TrafficBreakdownSummary> result = new ArrayList<>();
        for (BreakdownAccumulator accumulator : grouped.values()) {
            result.add(accumulator.toSummary());
        }
        result.sort(Comparator.comparingLong(TrafficBreakdownSummary::attempts).reversed()
                .thenComparing(TrafficBreakdownSummary::pool)
                .thenComparing(TrafficBreakdownSummary::requestType));
        return result;
    }

    private Map<String, ModelTrafficProfile> loadProfiles(int days) {
        LocalDate from = LocalDate.now().minusDays(days - 1L);
        Map<String, ModelTrafficProfile> profiles = new LinkedHashMap<>();
        for (ModelTrafficDailyEntity row : repository.findByDateGreaterThanEqual(from)) {
            ModelTrafficProfile daily = new ModelTrafficProfile(
                    row.getAttempts(), row.getSuccesses(), row.getFailures(), row.getRateLimited(),
                    row.getRegionBlocked(), row.getTimeouts(), row.getTotalLatencyMillis(), row.getMaxLatencyMillis());
            profiles.merge(row.getModelId(), daily, ModelTrafficProfile::plus);
        }
        return Collections.unmodifiableMap(profiles);
    }

    private Map<String, ModelTrafficProfile> loadBreakdownProfiles(int days, String pool, String requestType) {
        LocalDate from = LocalDate.now().minusDays(days - 1L);
        Map<String, ModelTrafficProfile> profiles = new LinkedHashMap<>();
        for (ModelTrafficBreakdownDailyEntity row : breakdownRepository.findByDateGreaterThanEqual(from)) {
            if (!pool.equalsIgnoreCase(row.getPool()) || !requestType.equalsIgnoreCase(row.getRequestType())) {
                continue;
            }
            ModelTrafficProfile daily = new ModelTrafficProfile(
                    row.getAttempts(), row.getSuccesses(), row.getFailures(), row.getRateLimited(),
                    row.getRegionBlocked(), row.getTimeouts(), row.getTotalLatencyMillis(), row.getMaxLatencyMillis());
            profiles.merge(row.getModelId(), daily, ModelTrafficProfile::plus);
        }
        return Collections.unmodifiableMap(profiles);
    }

    private void recordAggregateWithRepository(String modelId, LocalDate date, boolean success, long latencyMillis,
                                               boolean rateLimited, boolean regionBlocked, boolean timeout) {
        ModelTrafficDailyEntity entity = repository.findByModelIdAndDate(modelId, date)
                .orElseGet(() -> {
                    ModelTrafficDailyEntity created = new ModelTrafficDailyEntity();
                    created.setId(deterministicId(modelId, date));
                    created.setModelId(modelId);
                    created.setDate(date);
                    return created;
                });
        applyAggregate(entity, success, latencyMillis, rateLimited, regionBlocked, timeout);
        repository.save(entity);
    }

    private void recordAggregateAtomically(String modelId, LocalDate date, boolean success, long latencyMillis,
                                           boolean rateLimited, boolean regionBlocked, boolean timeout) {
        Timestamp now = Timestamp.valueOf(LocalDateTime.now());
        int updated = incrementAggregate(modelId, date, success, latencyMillis, rateLimited, regionBlocked, timeout, now);
        if (updated == 0) {
            try {
                jdbcTemplate.update(
                        "INSERT INTO model_traffic_daily(id, model_id, date, attempts, successes, failures, "
                                + "rate_limited, region_blocked, timeouts, total_latency_millis, "
                                + "max_latency_millis, last_updated_at) VALUES (?, ?, ?, 0, 0, 0, 0, 0, 0, 0, 0, ?)",
                        deterministicId(modelId, date), modelId, Date.valueOf(date), now);
            } catch (DataAccessException race) {
                // Another instance inserted the same natural-key row.
            }
            updated = incrementAggregate(modelId, date, success, latencyMillis, rateLimited, regionBlocked, timeout, now);
        }
        if (updated == 0) {
            throw new IllegalStateException("model traffic row update failed");
        }
    }

    private int incrementAggregate(String modelId, LocalDate date, boolean success, long latencyMillis,
                                   boolean rateLimited, boolean regionBlocked, boolean timeout, Timestamp now) {
        return jdbcTemplate.update(
                "UPDATE model_traffic_daily SET attempts = attempts + 1, "
                        + "successes = successes + ?, failures = failures + ?, "
                        + "rate_limited = rate_limited + ?, region_blocked = region_blocked + ?, "
                        + "timeouts = timeouts + ?, total_latency_millis = total_latency_millis + ?, "
                        + "max_latency_millis = CASE WHEN max_latency_millis < ? THEN ? ELSE max_latency_millis END, "
                        + "last_updated_at = ? WHERE model_id = ? AND date = ?",
                success ? 1 : 0, success ? 0 : 1, rateLimited ? 1 : 0, regionBlocked ? 1 : 0,
                timeout ? 1 : 0, latencyMillis, latencyMillis, latencyMillis, now, modelId, Date.valueOf(date));
    }

    private void recordBreakdownWithRepository(String modelId, String pool, String requestType, LocalDate date,
                                               boolean success, long latencyMillis, boolean rateLimited,
                                               boolean regionBlocked, boolean timeout) {
        ModelTrafficBreakdownDailyEntity entity = breakdownRepository
                .findByModelIdAndPoolAndRequestTypeAndDate(modelId, pool, requestType, date)
                .orElseGet(() -> {
                    ModelTrafficBreakdownDailyEntity created = new ModelTrafficBreakdownDailyEntity();
                    created.setId(deterministicBreakdownId(modelId, pool, requestType, date));
                    created.setModelId(modelId);
                    created.setPool(pool);
                    created.setRequestType(requestType);
                    created.setDate(date);
                    return created;
                });
        applyBreakdown(entity, success, latencyMillis, rateLimited, regionBlocked, timeout);
        breakdownRepository.save(entity);
    }

    private void recordBreakdownAtomically(String modelId, String pool, String requestType, LocalDate date,
                                           boolean success, long latencyMillis, boolean rateLimited,
                                           boolean regionBlocked, boolean timeout) {
        Timestamp now = Timestamp.valueOf(LocalDateTime.now());
        int updated = incrementBreakdown(modelId, pool, requestType, date, success, latencyMillis,
                rateLimited, regionBlocked, timeout, now);
        if (updated == 0) {
            try {
                jdbcTemplate.update(
                        "INSERT INTO model_traffic_breakdown_daily(id, model_id, pool, request_type, date, "
                                + "attempts, successes, failures, rate_limited, region_blocked, timeouts, "
                                + "total_latency_millis, max_latency_millis, last_updated_at) "
                                + "VALUES (?, ?, ?, ?, ?, 0, 0, 0, 0, 0, 0, 0, 0, ?)",
                        deterministicBreakdownId(modelId, pool, requestType, date),
                        modelId, pool, requestType, Date.valueOf(date), now);
            } catch (DataAccessException race) {
                // Another instance inserted the dimension row.
            }
            updated = incrementBreakdown(modelId, pool, requestType, date, success, latencyMillis,
                    rateLimited, regionBlocked, timeout, now);
        }
        if (updated == 0) {
            throw new IllegalStateException("model traffic breakdown row update failed");
        }
    }

    private int incrementBreakdown(String modelId, String pool, String requestType, LocalDate date,
                                   boolean success, long latencyMillis, boolean rateLimited,
                                   boolean regionBlocked, boolean timeout, Timestamp now) {
        return jdbcTemplate.update(
                "UPDATE model_traffic_breakdown_daily SET attempts = attempts + 1, "
                        + "successes = successes + ?, failures = failures + ?, "
                        + "rate_limited = rate_limited + ?, region_blocked = region_blocked + ?, "
                        + "timeouts = timeouts + ?, total_latency_millis = total_latency_millis + ?, "
                        + "max_latency_millis = CASE WHEN max_latency_millis < ? THEN ? ELSE max_latency_millis END, "
                        + "last_updated_at = ? WHERE model_id = ? AND pool = ? AND request_type = ? AND date = ?",
                success ? 1 : 0, success ? 0 : 1, rateLimited ? 1 : 0, regionBlocked ? 1 : 0,
                timeout ? 1 : 0, latencyMillis, latencyMillis, latencyMillis, now,
                modelId, pool, requestType, Date.valueOf(date));
    }

    private void applyAggregate(ModelTrafficDailyEntity entity, boolean success, long latencyMillis,
                                boolean rateLimited, boolean regionBlocked, boolean timeout) {
        entity.setAttempts(entity.getAttempts() + 1);
        if (success) {
            entity.setSuccesses(entity.getSuccesses() + 1);
        } else {
            entity.setFailures(entity.getFailures() + 1);
        }
        if (rateLimited) {
            entity.setRateLimited(entity.getRateLimited() + 1);
        }
        if (regionBlocked) {
            entity.setRegionBlocked(entity.getRegionBlocked() + 1);
        }
        if (timeout) {
            entity.setTimeouts(entity.getTimeouts() + 1);
        }
        entity.setTotalLatencyMillis(entity.getTotalLatencyMillis() + latencyMillis);
        entity.setMaxLatencyMillis(Math.max(entity.getMaxLatencyMillis(), latencyMillis));
        entity.setLastUpdatedAt(LocalDateTime.now());
    }

    private void applyBreakdown(ModelTrafficBreakdownDailyEntity entity, boolean success, long latencyMillis,
                                boolean rateLimited, boolean regionBlocked, boolean timeout) {
        entity.setAttempts(entity.getAttempts() + 1);
        if (success) {
            entity.setSuccesses(entity.getSuccesses() + 1);
        } else {
            entity.setFailures(entity.getFailures() + 1);
        }
        if (rateLimited) {
            entity.setRateLimited(entity.getRateLimited() + 1);
        }
        if (regionBlocked) {
            entity.setRegionBlocked(entity.getRegionBlocked() + 1);
        }
        if (timeout) {
            entity.setTimeouts(entity.getTimeouts() + 1);
        }
        entity.setTotalLatencyMillis(entity.getTotalLatencyMillis() + latencyMillis);
        entity.setMaxLatencyMillis(Math.max(entity.getMaxLatencyMillis(), latencyMillis));
        entity.setLastUpdatedAt(LocalDateTime.now());
    }

    private void recordHourlyWithRepository(String modelId, String pool, String requestType,
                                            LocalDateTime hourStart, boolean success, long latencyMillis,
                                            boolean rateLimited, boolean regionBlocked, boolean timeout) {
        ModelTrafficHourlyEntity entity = hourlyRepository
                .findByModelIdAndPoolAndRequestTypeAndHourStart(modelId, pool, requestType, hourStart)
                .orElseGet(() -> {
                    ModelTrafficHourlyEntity created = new ModelTrafficHourlyEntity();
                    created.setId(deterministicHourlyId(modelId, pool, requestType, hourStart));
                    created.setModelId(modelId);
                    created.setPool(pool);
                    created.setRequestType(requestType);
                    created.setHourStart(hourStart);
                    return created;
                });
        applyHourly(entity, success, latencyMillis, rateLimited, regionBlocked, timeout);
        hourlyRepository.save(entity);
    }

    private void recordHourlyAtomically(String modelId, String pool, String requestType,
                                        LocalDateTime hourStart, boolean success, long latencyMillis,
                                        boolean rateLimited, boolean regionBlocked, boolean timeout) {
        Timestamp hourTimestamp = Timestamp.valueOf(hourStart);
        Timestamp now = Timestamp.valueOf(LocalDateTime.now());
        int updated = incrementHourly(modelId, pool, requestType, hourTimestamp,
                success, latencyMillis, rateLimited, regionBlocked, timeout, now);
        if (updated == 0) {
            try {
                jdbcTemplate.update(
                        "INSERT INTO model_traffic_hourly(id, model_id, pool, request_type, hour_start, "
                                + "attempts, successes, failures, rate_limited, region_blocked, timeouts, "
                                + "total_latency_millis, max_latency_millis, last_updated_at) "
                                + "VALUES (?, ?, ?, ?, ?, 0, 0, 0, 0, 0, 0, 0, 0, ?)",
                        deterministicHourlyId(modelId, pool, requestType, hourStart),
                        modelId, pool, requestType, hourTimestamp, now);
            } catch (DataAccessException race) {
                // Another instance inserted the same hourly dimension row.
            }
            updated = incrementHourly(modelId, pool, requestType, hourTimestamp,
                    success, latencyMillis, rateLimited, regionBlocked, timeout, now);
        }
        if (updated == 0) {
            throw new IllegalStateException("model traffic hourly row update failed");
        }
    }

    private int incrementHourly(String modelId, String pool, String requestType, Timestamp hourStart,
                                boolean success, long latencyMillis, boolean rateLimited,
                                boolean regionBlocked, boolean timeout, Timestamp now) {
        return jdbcTemplate.update(
                "UPDATE model_traffic_hourly SET attempts = attempts + 1, "
                        + "successes = successes + ?, failures = failures + ?, "
                        + "rate_limited = rate_limited + ?, region_blocked = region_blocked + ?, "
                        + "timeouts = timeouts + ?, total_latency_millis = total_latency_millis + ?, "
                        + "max_latency_millis = CASE WHEN max_latency_millis < ? THEN ? ELSE max_latency_millis END, "
                        + "last_updated_at = ? WHERE model_id = ? AND pool = ? AND request_type = ? AND hour_start = ?",
                success ? 1 : 0, success ? 0 : 1, rateLimited ? 1 : 0, regionBlocked ? 1 : 0,
                timeout ? 1 : 0, latencyMillis, latencyMillis, latencyMillis, now,
                modelId, pool, requestType, hourStart);
    }

    private void applyHourly(ModelTrafficHourlyEntity entity, boolean success, long latencyMillis,
                             boolean rateLimited, boolean regionBlocked, boolean timeout) {
        entity.setAttempts(entity.getAttempts() + 1);
        if (success) {
            entity.setSuccesses(entity.getSuccesses() + 1);
        } else {
            entity.setFailures(entity.getFailures() + 1);
        }
        if (rateLimited) {
            entity.setRateLimited(entity.getRateLimited() + 1);
        }
        if (regionBlocked) {
            entity.setRegionBlocked(entity.getRegionBlocked() + 1);
        }
        if (timeout) {
            entity.setTimeouts(entity.getTimeouts() + 1);
        }
        entity.setTotalLatencyMillis(entity.getTotalLatencyMillis() + latencyMillis);
        entity.setMaxLatencyMillis(Math.max(entity.getMaxLatencyMillis(), latencyMillis));
        entity.setLastUpdatedAt(LocalDateTime.now());
    }

    private String deterministicHourlyId(String modelId, String pool, String requestType,
                                         LocalDateTime hourStart) {
        return hash(hourStart + "\u0000" + modelId + "\u0000" + pool + "\u0000" + requestType);
    }

    private LocalDateTime toLocalDateTime(Object value) {
        if (value instanceof Timestamp timestamp) {
            return timestamp.toLocalDateTime().truncatedTo(ChronoUnit.HOURS);
        }
        if (value instanceof LocalDateTime dateTime) {
            return dateTime.truncatedTo(ChronoUnit.HOURS);
        }
        if (value instanceof Number number) {
            long epochMillis = number.longValue();
            if (Math.abs(epochMillis) < 100_000_000_000L) {
                epochMillis *= 1_000L;
            }
            return LocalDateTime.ofInstant(Instant.ofEpochMilli(epochMillis), ZoneId.systemDefault())
                    .truncatedTo(ChronoUnit.HOURS);
        }
        String text = String.valueOf(value).trim().replace(' ', 'T');
        try {
            return LocalDateTime.parse(text).truncatedTo(ChronoUnit.HOURS);
        } catch (RuntimeException exception) {
            throw new IllegalArgumentException("Unsupported hourly date value: " + value, exception);
        }
    }

    private String deterministicId(String modelId, LocalDate date) {
        return hash(date + "\u0000" + modelId);
    }

    private String deterministicBreakdownId(String modelId, String pool, String requestType, LocalDate date) {
        return hash(date + "\u0000" + modelId + "\u0000" + pool + "\u0000" + requestType);
    }

    private String hash(String source) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(source.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 unavailable", exception);
        }
    }

    private int normalizeDays(int requestedDays) {
        int days = requestedDays <= 0 ? properties.getTraffic().getWindowDays() : requestedDays;
        return Math.max(1, Math.min(90, days));
    }

    private String normalizePool(String value) {
        if (value == null || value.isBlank()) {
            return "unknown";
        }
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        return normalized.length() > 32 ? normalized.substring(0, 32) : normalized;
    }

    private String normalizeRequestType(String value) {
        if (value == null || value.isBlank()) {
            return "STANDARD";
        }
        String normalized = value.trim().toUpperCase(Locale.ROOT);
        return normalized.length() > 32 ? normalized.substring(0, 32) : normalized;
    }

    private double clamp(double value) {
        return Math.max(0.0D, Math.min(1.0D, value));
    }

    private final class BreakdownAccumulator {
        private final String pool;
        private final String requestType;
        private long attempts;
        private long successes;
        private long failures;
        private long rateLimited;
        private long regionBlocked;
        private long timeouts;
        private long totalLatencyMillis;
        private long maxLatencyMillis;

        private BreakdownAccumulator(String pool, String requestType) {
            this.pool = pool;
            this.requestType = requestType;
        }

        private void add(ModelTrafficBreakdownDailyEntity row) {
            attempts += row.getAttempts();
            successes += row.getSuccesses();
            failures += row.getFailures();
            rateLimited += row.getRateLimited();
            regionBlocked += row.getRegionBlocked();
            timeouts += row.getTimeouts();
            totalLatencyMillis += row.getTotalLatencyMillis();
            maxLatencyMillis = Math.max(maxLatencyMillis, row.getMaxLatencyMillis());
        }

        private TrafficBreakdownSummary toSummary() {
            double avgLatency = attempts == 0 ? 0.0D : (double) totalLatencyMillis / attempts;
            return new TrafficBreakdownSummary(pool, requestType, attempts, successes, failures,
                    rateLimited, regionBlocked, timeouts, totalLatencyMillis, maxLatencyMillis,
                    attempts == 0 ? 0.0D : (double) successes / attempts,
                    attempts == 0 ? 0.0D : (double) rateLimited / attempts,
                    Math.round(avgLatency * 10_000.0D) / 10_000.0D);
        }
    }
}