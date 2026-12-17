package com.openrouter.relay.error;

public enum UpstreamErrorType {
    RATE_LIMITED,
    REGION_BLOCKED,
    TIMEOUT,
    CONNECTION,
    INVALID_REQUEST,
    AUTH,
    UNKNOWN
}
