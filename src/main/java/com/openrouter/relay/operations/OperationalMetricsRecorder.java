package com.openrouter.relay.operations;

public interface OperationalMetricsRecorder {

    void incrementEntryRequests();

    void incrementRateLimited();

    void incrementQueueRejected();

    void recordChat(boolean success);

    void recordUpstreamAttempt(boolean success);

    void incrementSwitch();

    void incrementRateLimitCooldown();

    void incrementUpstreamBackoff();

    OperationalMetricsRecorder NOOP = new OperationalMetricsRecorder() {
        @Override public void incrementEntryRequests() { }
        @Override public void incrementRateLimited() { }
        @Override public void incrementQueueRejected() { }
        @Override public void recordChat(boolean success) { }
        @Override public void recordUpstreamAttempt(boolean success) { }
        @Override public void incrementSwitch() { }
        @Override public void incrementRateLimitCooldown() { }
        @Override public void incrementUpstreamBackoff() { }
    };
}