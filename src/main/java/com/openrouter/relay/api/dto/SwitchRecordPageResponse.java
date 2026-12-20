package com.openrouter.relay.api.dto;

import com.openrouter.relay.scheduler.fallback.SwitchRecord;
import lombok.Builder;
import lombok.Data;

import java.util.List;

@Data
@Builder
public class SwitchRecordPageResponse {
    private final int page;
    private final int size;
    private final long totalElements;
    private final int totalPages;
    private final List<SwitchRecord> items;
}