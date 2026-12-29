package com.veronicadavichi.mcprestbridge.infra.service;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

/**
 * Redis-backed snowflake worker-id lease:
 * {@code mcp:worker:{id}} with SET NX PX 30000 and a renewal every 10 seconds.
 */
public final class WorkerLease implements AutoCloseable {

    static final Duration DEFAULT_TTL = Duration.ofSeconds(30);
    static final Duration DEFAULT_RENEW = Duration.ofSeconds(10);

    private static final Logger log = LoggerFactory.getLogger(WorkerLease.class);

    private static final DefaultRedisScript<Long> RENEW_SCRIPT = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] then "
                    + "return redis.call('pexpire', KEYS[1], ARGV[2]) else return 0 end",
            Long.class);
    private static final DefaultRedisScript<Long> RELEASE_SCRIPT = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] then "
                    + "return redis.call('del', KEYS[1]) else return 0 end",
            Long.class);

    private final StringRedisTemplate redis;
    private final int workerId;
    private final String key;
    private final String ownerToken = UUID.randomUUID().toString();
    private final Runnable onLost;
    private final Duration ttl;
    private final Duration renewEvery;
    private final AtomicBoolean lost = new AtomicBoolean();
    private ScheduledExecutorService scheduler;

    WorkerLease(StringRedisTemplate redis, int workerId, Runnable onLost) {
        this(redis, workerId, onLost, DEFAULT_TTL, DEFAULT_RENEW);
    }

    WorkerLease(
            StringRedisTemplate redis,
            int workerId,
            Runnable onLost,
            Duration ttl,
            Duration renewEvery) {
        this.redis = redis;
        this.workerId = workerId;
        this.key = "mcp:worker:" + workerId;
        this.onLost = onLost;
        this.ttl = ttl;
        this.renewEvery = renewEvery;
    }

    void acquire() {
        Boolean acquired = redis.opsForValue().setIfAbsent(key, ownerToken, ttl);
        if (!Boolean.TRUE.equals(acquired)) {
            throw new IllegalStateException(
                    "SNOWFLAKE_WORKER_ID " + workerId + " is already in use (Redis key " + key + ")");
        }
    }

    boolean renewNow() {
        Long result = redis.execute(
                RENEW_SCRIPT, List.of(key), ownerToken, String.valueOf(ttl.toMillis()));
        boolean renewed = result != null && result == 1L;
        log.debug("Worker lease renew for workerId={}: {}", workerId, renewed ? "renewed" : "rejected");
        if (!renewed) {
            lose();
        }
        return renewed;
    }

    void start() {
        if (scheduler != null) {
            return;
        }
        scheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "mcp-worker-lease-" + workerId);
            thread.setDaemon(true);
            return thread;
        });
        scheduler.scheduleWithFixedDelay(
                this::safeRenew, renewEvery.toMillis(), renewEvery.toMillis(), TimeUnit.MILLISECONDS);
    }

    private void safeRenew() {
        if (lost.get()) {
            return;
        }
        try {
            renewNow();
        } catch (RuntimeException ex) {
            if (connectionFactoryStopped(ex)) {
                // The application context is closing, or (in tests) paused by the
                // Spring test context cache; its Redis connection factory is
                // stopped, so this is not a lost lease.
                log.debug("Skipping worker lease renewal for workerId={} while context is stopped", workerId, ex);
                return;
            }
            log.error("Worker lease renewal failed for workerId={}", workerId, ex);
            lose();
        }
    }

    private static boolean connectionFactoryStopped(Throwable failure) {
        for (Throwable current = failure; current != null; current = current.getCause()) {
            if (current instanceof IllegalStateException
                    && current.getMessage() != null
                    && (current.getMessage().contains("LettuceConnectionFactory has been STOPPED")
                            || current.getMessage().contains("LettuceConnectionFactory is STOPPING"))) {
                return true;
            }
        }
        return false;
    }

    private void lose() {
        if (lost.compareAndSet(false, true)) {
            log.error("Worker lease lost for workerId={}; stopping the instance", workerId);
            try {
                onLost.run();
            } catch (RuntimeException ex) {
                log.error("Worker lease lost callback failed", ex);
            }
            ScheduledExecutorService current = scheduler;
            if (current != null) {
                current.shutdown();
            }
        }
    }

    boolean isLost() {
        return lost.get();
    }

    String key() {
        return key;
    }

    @Override
    public void close() {
        ScheduledExecutorService current = scheduler;
        if (current != null) {
            current.shutdownNow();
            scheduler = null;
        }
        try {
            redis.execute(RELEASE_SCRIPT, List.of(key), ownerToken);
        } catch (RuntimeException ex) {
            log.warn("Failed to release worker lease for workerId={}", workerId);
        }
    }
}
