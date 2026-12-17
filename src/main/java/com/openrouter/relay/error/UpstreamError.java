package com.openrouter.relay.error;

import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class UpstreamError extends RuntimeException {

    private final int status;
    private final UpstreamErrorType type;
    private long retryAfterMillis;

    public UpstreamError(int status, UpstreamErrorType type, String message) {
        super(message);
        this.status = status;
        this.type = type;
    }
}