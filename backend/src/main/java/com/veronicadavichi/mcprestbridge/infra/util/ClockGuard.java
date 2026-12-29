package com.veronicadavichi.mcprestbridge.infra.util;

import java.time.Clock;

/**
 * Monotonic wall-clock guard shared by startup checks and snowflake ID generation.
 *
 * <p>Small backward jumps (up to 5 ms) are absorbed by keeping the previous
 * timestamp. Larger jumps fail startup or the operation that observes them.
 */
public final class ClockGuard {

    public static final long MAX_ROLLBACK_MS = 5;

    private final Clock clock;
    private long lastMillis;

    public ClockGuard(Clock clock) {
        this.clock = clock;
        this.lastMillis = clock.millis();
    }

    public synchronized long now() {
        long current = clock.millis();
        if (current + MAX_ROLLBACK_MS < lastMillis) {
            throw new ClockMovedBackwardsException(current, lastMillis, MAX_ROLLBACK_MS);
        }
        if (current > lastMillis) {
            lastMillis = current;
        }
        return lastMillis;
    }

    public synchronized void verifyStartup() {
        now();
    }

    public synchronized long lastMillis() {
        return lastMillis;
    }
}
