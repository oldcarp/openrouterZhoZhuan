package com.openrouter.relay.governance;

public record GovernanceSnapshotArchiveResult(
        String status,
        String target,
        String location,
        String error
) {
    public boolean archived() {
        return "ARCHIVED".equals(status);
    }
}