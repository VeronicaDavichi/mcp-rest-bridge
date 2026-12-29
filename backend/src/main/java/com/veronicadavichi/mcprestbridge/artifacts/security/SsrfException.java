package com.veronicadavichi.mcprestbridge.artifacts.security;

/** SSRF policy rejection; {@code reason} is a stable low-cardinality audit tag. */
public class SsrfException extends RuntimeException {

    private final String reason;

    public SsrfException(String message, String reason) {
        super(message);
        this.reason = reason;
    }

    public String reason() {
        return reason;
    }
}
