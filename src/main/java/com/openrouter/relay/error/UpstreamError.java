package com.openrouter.relay.error;

import lombok.Getter;

@Getter
public class UpstreamError extends RuntimeException {

    private final int status;
    private final UpstreamErrorType type;

    public UpstreamError(int status, UpstreamErrorType type, String message) {
        super(message);
        this.status = status;
        this.type = type;
    }
}
