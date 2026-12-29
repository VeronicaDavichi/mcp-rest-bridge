package com.mcpbridge.infra;

/**
 * Raised when the wall clock moved backwards beyond the allowed tolerance.
 */
public class ClockMovedBackwardsException extends RuntimeException {

    public ClockMovedBackwardsException(long currentMillis, long lastMillis, long allowedMillis) {
        super("Clock moved backwards by " + (lastMillis - currentMillis)
                + " ms (allowed <= " + allowedMillis + " ms)");
    }
}
