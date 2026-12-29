package com.veronicadavichi.mcprestbridge.modules.apifox.client;

/**
 * Internal failure classification for Apifox Open API calls. User-facing
 * messages are produced by {@code ApifoxService}; upstream response bodies and
 * credentials never travel in this exception.
 */
public class ApifoxApiException extends RuntimeException {

    public enum Kind {
        UNAUTHORIZED,
        FORBIDDEN,
        NOT_FOUND,
        BAD_REQUEST,
        RATE_LIMITED,
        UPSTREAM_ERROR,
        TIMEOUT,
        NETWORK,
        REDIRECT,
        INVALID_RESPONSE,
        RESPONSE_TOO_LARGE
    }

    private final Kind kind;
    private final int status;

    public ApifoxApiException(Kind kind, int status) {
        super(kind.name());
        this.kind = kind;
        this.status = status;
    }

    public ApifoxApiException(Kind kind, int status, Throwable cause) {
        super(kind.name(), cause);
        this.kind = kind;
        this.status = status;
    }

    public Kind kind() {
        return kind;
    }

    public int status() {
        return status;
    }
}
