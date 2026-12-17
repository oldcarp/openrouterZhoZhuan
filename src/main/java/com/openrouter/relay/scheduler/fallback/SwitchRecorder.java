package com.openrouter.relay.scheduler.fallback;

import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

public class SwitchRecorder {

    private static final int MAX_RECORDS = 1000;
    private final List<SwitchRecord> records = new CopyOnWriteArrayList<>();

    public void record(String sessionId, String fromModel, String toModel, String reason) {
        records.add(new SwitchRecord(LocalDateTime.now(), sessionId, fromModel, toModel, reason, "success"));
        while (records.size() > MAX_RECORDS) {
            records.remove(0);
        }
    }

    public List<SwitchRecord> records() {
        return records.stream().toList();
    }
}
