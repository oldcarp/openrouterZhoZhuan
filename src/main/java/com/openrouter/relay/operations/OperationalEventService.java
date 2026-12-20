package com.openrouter.relay.operations;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.openrouter.relay.exception.ApiException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

@Service
public class OperationalEventService {

    private static final Pattern SAFE_EVENT = Pattern.compile("[a-z0-9._-]+");
    private static final Set<String> ALLOWED_STATUSES = Set.of("success", "degraded", "warning", "failed");
    private static final int MAX_DETAILS_BYTES = 16_384;

    private final OperationalEventRepository repository;
    private final ObjectMapper objectMapper;

    public OperationalEventService(OperationalEventRepository repository, ObjectMapper objectMapper) {
        this.repository = repository;
        this.objectMapper = objectMapper;
    }

    @Transactional
    public OperationalEventEntity record(OperationalEventSpec spec) {
        if (spec == null) {
            throw ApiException.badRequest("运维事件不能为空");
        }
        String eventType = normalizeToken(spec.eventType(), "eventType", 32);
        String status = normalizeToken(spec.status(), "status", 32);
        if (!ALLOWED_STATUSES.contains(status)) {
            throw ApiException.badRequest("status 仅支持 success/degraded/warning/failed");
        }
        String source = spec.source() == null || spec.source().isBlank()
                ? null : truncate(spec.source().trim(), 128);
        LocalDateTime occurredAt = spec.occurredAt() == null ? LocalDateTime.now() : spec.occurredAt();
        LocalDateTime now = LocalDateTime.now();
        if (occurredAt.isAfter(now.plusMinutes(5))) {
            throw ApiException.badRequest("occurredAt 不能显著晚于当前时间");
        }
        String detailsJson = serializeDetails(spec.details());
        OperationalEventEntity entity = new OperationalEventEntity();
        entity.setEventType(eventType);
        entity.setStatus(status);
        entity.setSource(source);
        entity.setDetailsJson(detailsJson);
        entity.setOccurredAt(occurredAt);
        entity.setRecordedAt(now);
        return repository.save(entity);
    }

    @Transactional(readOnly = true)
    public OperationalEventSummary summary(int requestedDays) {
        int days = Math.max(1, Math.min(90, requestedDays <= 0 ? 7 : requestedDays));
        LocalDateTime from = LocalDateTime.now().minusDays(days - 1L);
        List<OperationalEventEntity> events =
                repository.findByOccurredAtGreaterThanEqualOrderByOccurredAtDesc(from);
        long successes = 0L, degraded = 0L, failed = 0L;
        Map<String, Long> byType = new LinkedHashMap<>();
        Map<String, Long> byStatus = new LinkedHashMap<>();
        Map<String, long[]> typeCounts = new LinkedHashMap<>();
        LocalDateTime oldest = null;
        LocalDateTime newest = null;
        for (OperationalEventEntity event : events) {
            byType.merge(event.getEventType(), 1L, Long::sum);
            byStatus.merge(event.getStatus(), 1L, Long::sum);
            long[] counts = typeCounts.computeIfAbsent(event.getEventType(), key -> new long[4]);
            counts[0]++;
            switch (event.getStatus()) {
                case "success" -> { successes++; counts[1]++; }
                case "degraded", "warning" -> { degraded++; counts[2]++; }
                case "failed" -> { failed++; counts[3]++; }
                default -> { }
            }
            if (oldest == null || event.getOccurredAt().isBefore(oldest)) {
                oldest = event.getOccurredAt();
            }
            if (newest == null || event.getOccurredAt().isAfter(newest)) {
                newest = event.getOccurredAt();
            }
        }
        List<OperationalEventSummary.TypeSummary> typeSummaries = new ArrayList<>();
        for (Map.Entry<String, long[]> entry : typeCounts.entrySet()) {
            long[] counts = entry.getValue();
            typeSummaries.add(new OperationalEventSummary.TypeSummary(
                    entry.getKey(), counts[0], counts[1], counts[2], counts[3]));
        }
        typeSummaries.sort(Comparator.comparingLong(OperationalEventSummary.TypeSummary::total).reversed()
                .thenComparing(OperationalEventSummary.TypeSummary::eventType));
        return new OperationalEventSummary(days, events.size(), successes, degraded, failed,
                byType, byStatus, typeSummaries, oldest, newest);
    }

    private String normalizeToken(String raw, String field, int maxLength) {
        if (raw == null || raw.isBlank()) {
            throw ApiException.badRequest(field + " 不能为空");
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        if (normalized.length() > maxLength || !SAFE_EVENT.matcher(normalized).matches()) {
            throw ApiException.badRequest(field + " 格式不合法");
        }
        return normalized;
    }

    private String serializeDetails(Map<String, Object> details) {
        if (details == null || details.isEmpty()) {
            return "{}";
        }
        try {
            String json = objectMapper.writeValueAsString(details);
            if (json.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > MAX_DETAILS_BYTES) {
                throw ApiException.badRequest("details 超过 16384 字节限制");
            }
            return json;
        } catch (JsonProcessingException exception) {
            throw ApiException.badRequest("details 无法序列化");
        }
    }

    private String truncate(String value, int maxLength) {
        return value.length() <= maxLength ? value : value.substring(0, maxLength);
    }
}