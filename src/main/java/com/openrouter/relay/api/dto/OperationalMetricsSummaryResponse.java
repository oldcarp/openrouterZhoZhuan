package com.openrouter.relay.api.dto;

import com.openrouter.relay.operations.OperationalMetricsSummary;
import lombok.Builder;
import lombok.Data;

@Data
@Builder
public class OperationalMetricsSummaryResponse {
    private final int windowDays;
    private final long entryRequests;
    private final long rateLimited;
    private final long queueRejected;
    private final long chatRequests;
    private final long chatFailures;
    private final long upstreamAttempts;
    private final long upstreamFailures;
    private final long switches;
    private final long cooldowns;
    private final long backoffs;
    private final double entryRateLimitRate;
    private final double queueRejectionRate;
    private final double chatFailureRate;
    private final double upstreamErrorRate;
    private final double upstream429Rate;
    private final double switchRate;

    public static OperationalMetricsSummaryResponse from(OperationalMetricsSummary summary) {
        return OperationalMetricsSummaryResponse.builder()
                .windowDays(summary.windowDays())
                .entryRequests(summary.entryRequests())
                .rateLimited(summary.rateLimited())
                .queueRejected(summary.queueRejected())
                .chatRequests(summary.chatRequests())
                .chatFailures(summary.chatFailures())
                .upstreamAttempts(summary.upstreamAttempts())
                .upstreamFailures(summary.upstreamFailures())
                .switches(summary.switches())
                .cooldowns(summary.cooldowns())
                .backoffs(summary.backoffs())
                .entryRateLimitRate(summary.entryRateLimitRate())
                .queueRejectionRate(summary.queueRejectionRate())
                .chatFailureRate(summary.chatFailureRate())
                .upstreamErrorRate(summary.upstreamErrorRate())
                .upstream429Rate(summary.upstream429Rate())
                .switchRate(summary.switchRate())
                .build();
    }
}