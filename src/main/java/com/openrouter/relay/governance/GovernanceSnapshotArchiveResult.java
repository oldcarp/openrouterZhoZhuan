package com.openrouter.relay.governance;

public record GovernanceSnapshotArchiveResult(
        String status,
        String target,
        String location,
        String error,
        String objectKey,
        String bucket,
        String checksumSha256,
        long sizeBytes
) {
    public GovernanceSnapshotArchiveResult(String status, String target, String location, String error) {
        this(status, target, location, error, null, null, null, 0L);
    }

    public boolean archived() {
        return "ARCHIVED".equals(status);
    }
}