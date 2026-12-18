package com.openrouter.relay.scheduler.fallback;

import org.springframework.data.domain.PageRequest;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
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
        LocalDateTime now = LocalDateTime.now();
        records.add(new SwitchRecord(now, sessionId, fromModel, toModel, reason, "success"));
        repository.save(toEntity(now, sessionId, fromModel, toModel, reason));
        while (records.size() > MAX_RECORDS) {
            records.remove(0);
        }
    }

    public List<SwitchRecord> records() {
        List<SwitchRecord> persisted = new ArrayList<>(repository.findAllByOrderBySwitchTimeDesc(PageRequest.of(0, MAX_RECORDS)).stream()
                .map(this::toRecord)
                .toList());
        Optional<SwitchRecord> latestMemoryRecord = records.stream()
                .max(Comparator.comparing(SwitchRecord::time));
        if (latestMemoryRecord.isPresent()
                && persisted.stream().noneMatch(record -> record.equals(latestMemoryRecord.get()))) {
            persisted.add(latestMemoryRecord.get());
        }
        return persisted;
    }

    private SwitchRecordEntity toEntity(LocalDateTime time, String sessionId,
                                        String fromModel, String toModel, String reason) {
        SwitchRecordEntity entity = new SwitchRecordEntity();
        entity.setSwitchTime(time);
        entity.setSessionId(sessionId);
        entity.setFromModel(fromModel);
        entity.setToModel(toModel);
        entity.setReason(reason);
        entity.setStatus("success");
        return entity;
    }

    private SwitchRecord toRecord(SwitchRecordEntity entity) {
        return new SwitchRecord(entity.getSwitchTime(), entity.getSessionId(), entity.getFromModel(),
                entity.getToModel(), entity.getReason(), entity.getStatus());
    }
}