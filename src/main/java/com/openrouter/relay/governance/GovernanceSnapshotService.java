package com.openrouter.relay.governance;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.openrouter.relay.capacity.CapacityHourlyReport;
import com.openrouter.relay.capacity.CapacityHourlyService;
import com.openrouter.relay.config.RelayProperties;
import com.openrouter.relay.exception.ApiException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Slf4j
@Service
public class GovernanceSnapshotService {

    private static final int MAX_LIST_SIZE = 100;

    private final GovernanceReportSnapshotRepository repository;
    private final DataGovernanceService governanceService;
    private final DataGovernanceTrendService trendService;
    private final CapacityHourlyService hourlyService;
    private final GovernanceSnapshotArchiveService archiveService;
    private final GovernanceArchiveObjectService archiveObjectService;
    private final ObjectMapper objectMapper;
    private final RelayProperties properties;
    private final Clock clock;

    @Autowired
    public GovernanceSnapshotService(GovernanceReportSnapshotRepository repository,
                                     DataGovernanceService governanceService,
                                     DataGovernanceTrendService trendService,
                                     CapacityHourlyService hourlyService,
                                     GovernanceSnapshotArchiveService archiveService,
                                     GovernanceArchiveObjectService archiveObjectService,
                                     ObjectMapper objectMapper,
                                     RelayProperties properties) {
        this(repository, governanceService, trendService, hourlyService, archiveService,
                archiveObjectService, objectMapper, properties, Clock.systemDefaultZone());
    }

    GovernanceSnapshotService(GovernanceReportSnapshotRepository repository,
                              DataGovernanceService governanceService,
                              DataGovernanceTrendService trendService,
                              CapacityHourlyService hourlyService,
                              GovernanceSnapshotArchiveService archiveService,
                              ObjectMapper objectMapper,
                              RelayProperties properties,
                              Clock clock) {
        this(repository, governanceService, trendService, hourlyService, archiveService,
                null, objectMapper, properties, clock);
    }

    GovernanceSnapshotService(GovernanceReportSnapshotRepository repository,
                              DataGovernanceService governanceService,
                              DataGovernanceTrendService trendService,
                              CapacityHourlyService hourlyService,
                              GovernanceSnapshotArchiveService archiveService,
                              GovernanceArchiveObjectService archiveObjectService,
                              ObjectMapper objectMapper,
                              RelayProperties properties,
                              Clock clock) {
        this.repository = repository;
        this.governanceService = governanceService;
        this.trendService = trendService;
        this.hourlyService = hourlyService;
        this.archiveService = archiveService;
        this.archiveObjectService = archiveObjectService;
        this.objectMapper = objectMapper;
        this.properties = properties;
        this.clock = clock == null ? Clock.systemDefaultZone() : clock;
    }

    public GovernanceReportSnapshotEntity create(String rawTriggerType) {
        String triggerType = normalizeTrigger(rawTriggerType);
        RelayProperties.Governance.Snapshot config = properties.getGovernance().getSnapshot();
        LocalDateTime now = LocalDateTime.now(clock);
        GovernanceReport report = governanceService.report();
        GovernanceTrendReport trend = trendService.report(config.getWindowDays(), config.getHorizonDays());
        CapacityHourlyReport hourly = hourlyService.report(config.getHourlyDays(), config.getHourlyHorizonHours());
        GovernanceSnapshotPayload payload = new GovernanceSnapshotPayload(now, report, trend, hourly);
        byte[] payloadBytes = serialize(payload);
        String payloadJson = new String(payloadBytes, StandardCharsets.UTF_8);

        GovernanceReportSnapshotEntity entity = new GovernanceReportSnapshotEntity();
        entity.setId(UUID.randomUUID().toString());
        entity.setGeneratedAt(now);
        entity.setTriggerType(triggerType);
        entity.setWindowDays(config.getWindowDays());
        entity.setHorizonDays(config.getHorizonDays());
        entity.setHourlyDays(config.getHourlyDays());
        entity.setHourlyHorizonHours(config.getHourlyHorizonHours());
        entity.setDatasetCount(report.datasets().size());
        entity.setTotalRows(report.datasets().stream().mapToLong(GovernanceReport.DatasetSnapshot::totalRows).sum());
        entity.setEligibleRows(report.datasets().stream().mapToLong(GovernanceReport.DatasetSnapshot::eligibleRows).sum());
        entity.setArchiveStatus("PENDING");
        entity.setPayloadHash(sha256Hex(payloadBytes));
        entity.setPayloadSizeBytes(payloadBytes.length);
        entity.setPayloadJson(payloadJson);
        entity.setCreatedAt(now);
        entity.setUpdatedAt(now);
        GovernanceReportSnapshotEntity saved = repository.saveAndFlush(entity);
        return archiveAndSave(saved, payloadJson);
    }

    public List<GovernanceReportSnapshotEntity> list(Integer requestedLimit) {
        int limit = requestedLimit == null || requestedLimit <= 0
                ? 20 : Math.min(MAX_LIST_SIZE, requestedLimit);
        return repository.findAllByOrderByGeneratedAtDesc().stream().limit(limit).toList();
    }

    public GovernanceReportSnapshotEntity get(String id) {
        if (id == null || id.isBlank()) {
            throw ApiException.badRequest("快照 ID 不能为空");
        }
        return repository.findById(id.trim())
                .orElseThrow(() -> ApiException.notFound("治理快照不存在"));
    }

    public GovernanceReportSnapshotEntity archive(String id) {
        GovernanceReportSnapshotEntity entity = get(id);
        return archiveAndSave(entity, entity.getPayloadJson());
    }

    public GovernanceSnapshotPayload payload(GovernanceReportSnapshotEntity entity) {
        try {
            return objectMapper.readValue(entity.getPayloadJson(), GovernanceSnapshotPayload.class);
        } catch (Exception exception) {
            throw ApiException.unavailable("治理快照内容无法解析");
        }
    }

    public JsonNode rawPayload(GovernanceReportSnapshotEntity entity) {
        try {
            return objectMapper.readTree(entity.getPayloadJson());
        } catch (Exception exception) {
            throw ApiException.unavailable("治理快照内容无法解析");
        }
    }

    public GovernanceSnapshotDiff diff(String fromId, String toId) {
        GovernanceReportSnapshotEntity from = get(fromId);
        GovernanceReportSnapshotEntity to = get(toId);
        GovernanceSnapshotPayload fromPayload = payload(from);
        GovernanceSnapshotPayload toPayload = payload(to);
        Map<String, GovernanceReport.DatasetSnapshot> fromDatasets = datasetMap(fromPayload);
        Map<String, GovernanceReport.DatasetSnapshot> toDatasets = datasetMap(toPayload);
        Set<String> names = new LinkedHashSet<>(fromDatasets.keySet());
        names.addAll(toDatasets.keySet());
        List<GovernanceSnapshotDiff.DatasetDelta> deltas = new ArrayList<>();
        for (String name : names) {
            GovernanceReport.DatasetSnapshot left = fromDatasets.get(name);
            GovernanceReport.DatasetSnapshot right = toDatasets.get(name);
            long leftTotal = left == null ? 0L : left.totalRows();
            long rightTotal = right == null ? 0L : right.totalRows();
            long leftEligible = left == null ? 0L : left.eligibleRows();
            long rightEligible = right == null ? 0L : right.eligibleRows();
            deltas.add(new GovernanceSnapshotDiff.DatasetDelta(
                    name, leftTotal, rightTotal, rightTotal - leftTotal,
                    leftEligible, rightEligible, rightEligible - leftEligible,
                    left == null ? 0 : left.retentionDays(), right == null ? 0 : right.retentionDays(),
                    left == null ? "missing" : left.status(), right == null ? "missing" : right.status()));
        }
        long fromTotal = fromPayload.governanceReport().datasets().stream()
                .mapToLong(GovernanceReport.DatasetSnapshot::totalRows).sum();
        long toTotal = toPayload.governanceReport().datasets().stream()
                .mapToLong(GovernanceReport.DatasetSnapshot::totalRows).sum();
        long fromEligible = fromPayload.governanceReport().datasets().stream()
                .mapToLong(GovernanceReport.DatasetSnapshot::eligibleRows).sum();
        long toEligible = toPayload.governanceReport().datasets().stream()
                .mapToLong(GovernanceReport.DatasetSnapshot::eligibleRows).sum();
        return new GovernanceSnapshotDiff(
                from.getId(), to.getId(), from.getGeneratedAt(), to.getGeneratedAt(),
                from.getWindowDays(), to.getWindowDays(),
                toPayload.governanceReport().datasets().size() - fromPayload.governanceReport().datasets().size(),
                toTotal - fromTotal, toEligible - fromEligible,
                trendAttempts(toPayload) - trendAttempts(fromPayload),
                trendTokens(toPayload) - trendTokens(fromPayload),
                toPayload.hourlyCapacity().totalAttempts() - fromPayload.hourlyCapacity().totalAttempts(),
                deltas);
    }

    private GovernanceReportSnapshotEntity archiveAndSave(GovernanceReportSnapshotEntity entity, String payloadJson) {
        GovernanceSnapshotArchiveResult result;
        try {
            result = archiveService.archive(entity, payloadJson);
        } catch (RuntimeException exception) {
            String message = exception.getMessage() == null
                    ? exception.getClass().getSimpleName() : exception.getMessage();
            result = new GovernanceSnapshotArchiveResult("FAILED", "UNKNOWN", null,
                    message.length() > 512 ? message.substring(0, 512) : message);
        }
        entity.setArchiveStatus(result.status());
        entity.setArchiveTarget(result.target());
        entity.setArchiveLocation(result.location());
        entity.setArchiveError(result.error());
        entity.setUpdatedAt(LocalDateTime.now(clock));
        GovernanceReportSnapshotEntity saved = repository.save(entity);
        if (archiveObjectService != null && result.archived()) {
            try {
                archiveObjectService.recordArchived(saved, payloadJson, result);
            } catch (RuntimeException exception) {
                log.warn("记录治理归档对象索引失败, snapshot={}", saved.getId(), exception);
            }
        }
        return saved;
    }

    private byte[] serialize(GovernanceSnapshotPayload payload) {
        try {
            return objectMapper.writeValueAsBytes(payload);
        } catch (Exception exception) {
            throw ApiException.unavailable("治理快照序列化失败");
        }
    }

    private Map<String, GovernanceReport.DatasetSnapshot> datasetMap(GovernanceSnapshotPayload payload) {
        Map<String, GovernanceReport.DatasetSnapshot> result = new LinkedHashMap<>();
        for (GovernanceReport.DatasetSnapshot dataset : payload.governanceReport().datasets()) {
            result.put(dataset.dataset(), dataset);
        }
        return result;
    }

    private long trendAttempts(GovernanceSnapshotPayload payload) {
        return payload.trendReport().currentPeriod().stream()
                .mapToLong(GovernanceTrendReport.DailyPoint::trafficAttempts).sum();
    }

    private long trendTokens(GovernanceSnapshotPayload payload) {
        return payload.trendReport().currentPeriod().stream()
                .mapToLong(GovernanceTrendReport.DailyPoint::trafficTokens).sum();
    }

    private String normalizeTrigger(String raw) {
        if (raw == null || raw.isBlank()) {
            return "MANUAL";
        }
        String trigger = raw.trim().toUpperCase(Locale.ROOT);
        if (!"MANUAL".equals(trigger) && !"SCHEDULED".equals(trigger)) {
            throw ApiException.badRequest("triggerType 仅支持 MANUAL 或 SCHEDULED");
        }
        return trigger;
    }

    private String sha256Hex(byte[] value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 unavailable", exception);
        }
    }
}