package com.veronicadavichi.mcprestbridge.infra.util;

/**
 * Raised when the wall clock moved backwards beyond the allowed tolerance.
 */
public class ClockMovedBackwardsException extends RuntimeException {

    public ClockMovedBackwardsException(long currentMillis, long lastMillis, long allowedMillis) {
        super("Clock moved backwards by " + (lastMillis - currentMillis)
                + " ms (allowed <= " + allowedMillis + " ms)");
    }
}
