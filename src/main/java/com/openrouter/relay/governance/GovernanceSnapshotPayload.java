package com.openrouter.relay.governance;

import com.openrouter.relay.capacity.CapacityHourlyReport;

import java.time.LocalDateTime;

public record GovernanceSnapshotPayload(
        LocalDateTime generatedAt,
        GovernanceReport governanceReport,
        GovernanceTrendReport trendReport,
        CapacityHourlyReport hourlyCapacity
) {
}