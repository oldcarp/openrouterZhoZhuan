package com.openrouter.relay.scheduler.fallback;

import org.springframework.data.domain.PageRequest;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;

public class SwitchRecorder {

    private static final int MAX_RECORDS = 1000;
    private final List<SwitchRecord> records = new CopyOnWriteArrayList<>();
    private final SwitchRecordRepository repository;

    public SwitchRecorder(SwitchRecordRepository repository) {
        this.repository = repository;
    }

    public void record(String sessionId, String fromModel, String toModel, String reason) {
        record(new SwitchRecord(LocalDateTime.now(), sessionId, fromModel, toModel, reason, "success"));
    }

    public void record(SwitchRecord record) {
        SwitchRecord normalized = normalize(record);
        SwitchRecord stored = normalized;
        if (repository != null) {
            SwitchRecordEntity saved = repository.save(SwitchRecordMapper.toEntity(normalized));
            if (saved != null) {
                stored = SwitchRecordMapper.toRecord(saved);
            }
        }
        records.add(stored);
        while (records.size() > MAX_RECORDS) {
            records.remove(0);
        }
    }

    public List<SwitchRecord> records() {
        List<SwitchRecord> persisted = new ArrayList<>();
        if (repository != null) {
            var page = repository.findAllByOrderBySwitchTimeDesc(PageRequest.of(0, MAX_RECORDS));
            if (page != null) {
                persisted.addAll(page.stream().map(SwitchRecordMapper::toRecord).toList());
            }
        }
        Optional<SwitchRecord> latestMemoryRecord = records.stream()
                .max(Comparator.comparing(SwitchRecord::time, Comparator.nullsLast(Comparator.naturalOrder())));
        if (latestMemoryRecord.isPresent()
                && persisted.stream().noneMatch(record -> sameRecord(record, latestMemoryRecord.get()))) {
            persisted.add(latestMemoryRecord.get());
        }
        persisted.sort(Comparator.comparing(SwitchRecord::time, Comparator.nullsLast(Comparator.reverseOrder()))
                .thenComparing(SwitchRecord::id, Comparator.nullsLast(Comparator.reverseOrder())));
        return persisted;
    }

    private SwitchRecord normalize(SwitchRecord record) {
        Objects.requireNonNull(record, "record");
        return new SwitchRecord(
                record.id(),
                record.time() == null ? LocalDateTime.now() : record.time(),
                record.sessionId(),
                record.fromModel(),
                record.toModel(),
                record.reason(),
                record.status() == null || record.status().isBlank() ? "success" : record.status(),
                record.userId(),
                record.apiKeyId(),
                record.upstreamStatus(),
                record.errorType(),
                record.errorMessage(),
                record.backoffMillis() == null ? 0L : Math.max(0L, record.backoffMillis()),
                record.retryCount() == null ? 0 : Math.max(0, record.retryCount())
        );
    }

    private boolean sameRecord(SwitchRecord left, SwitchRecord right) {
        if (left.id() != null && right.id() != null) {
            return left.id().equals(right.id());
        }
        return left.equals(right);
    }
}