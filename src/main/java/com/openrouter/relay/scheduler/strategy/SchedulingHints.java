package com.openrouter.relay.scheduler.strategy;

public record SchedulingHints(
        boolean toolsRequested,
        boolean streaming,
        Integer maxOutputTokens
) {
    public static SchedulingHints defaults() {
        return new SchedulingHints(false, false, null);
    }

    public RequestType requestType() {
        if (toolsRequested) {
            return RequestType.TOOL_CALL;
        }
        if (streaming) {
            return RequestType.STREAMING;
        }
        return RequestType.STANDARD;
    }
}