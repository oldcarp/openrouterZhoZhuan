package com.openrouter.relay.api.dto;

import lombok.Builder;
import lombok.Data;

import java.util.List;

@Data
@Builder
public class ArchivedSessionPageResponse {
    private final int page;
    private final int size;
    private final long totalElements;
    private final int totalPages;
    private final List<ArchivedSessionSummaryResponse> items;
}