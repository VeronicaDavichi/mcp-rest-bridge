package com.veronicadavichi.mcprestbridge.infra.service;

import com.baomidou.mybatisplus.core.incrementer.IdentifierGenerator;
import java.time.Instant;
import com.veronicadavichi.mcprestbridge.infra.util.ClockGuard;

/**
 * 41-bit millisecond timestamp (epoch 2024-01-01T00:00:00Z) + 5-bit workerId
 * + 12-bit sequence. Clock rollback is delegated to {@link ClockGuard}; the
 * worker lease ensures two live instances cannot share a workerId.
 */
public class SnowflakeIdGenerator implements IdentifierGenerator {

    public static final Instant EPOCH = Instant.parse("2024-01-01T00:00:00Z");
    public static final long EPOCH_MILLIS = EPOCH.toEpochMilli();
    public static final int WORKER_ID_BITS = 5;
    public static final int SEQUENCE_BITS = 12;
    public static final long MAX_WORKER_ID = (1L << WORKER_ID_BITS) - 1;
    public static final long SEQUENCE_MASK = (1L << SEQUENCE_BITS) - 1;
    public static final int WORKER_ID_SHIFT = SEQUENCE_BITS;
    public static final int TIMESTAMP_SHIFT = SEQUENCE_BITS + WORKER_ID_BITS;

    private final ClockGuard clockGuard;
    private final long workerId;
    private long lastTimestamp = -1L;
    private long sequence;

    public SnowflakeIdGenerator(ClockGuard clockGuard, int workerId) {
        if (workerId < 0 || workerId > MAX_WORKER_ID) {
            throw new IllegalArgumentException("SNOWFLAKE_WORKER_ID must be between 0 and " + MAX_WORKER_ID);
        }
        this.clockGuard = clockGuard;
        this.workerId = workerId;
    }

    public synchronized long nextId() {
        long timestamp = clockGuard.now();
        if (timestamp < EPOCH_MILLIS) {
            throw new IllegalStateException("Clock is before the snowflake epoch 2024-01-01T00:00:00Z");
        }
        if (timestamp == lastTimestamp) {
            sequence = (sequence + 1) & SEQUENCE_MASK;
            if (sequence == 0) {
                timestamp = waitNextMillis();
            }
        } else {
            sequence = 0;
        }
        lastTimestamp = timestamp;
        return ((timestamp - EPOCH_MILLIS) << TIMESTAMP_SHIFT)
                | (workerId << WORKER_ID_SHIFT)
                | sequence;
    }

    @Override
    public Number nextId(Object entity) {
        return nextId();
    }

    private long waitNextMillis() {
        long timestamp = clockGuard.now();
        while (timestamp <= lastTimestamp) {
            timestamp = clockGuard.now();
        }
        return timestamp;
    }
}
