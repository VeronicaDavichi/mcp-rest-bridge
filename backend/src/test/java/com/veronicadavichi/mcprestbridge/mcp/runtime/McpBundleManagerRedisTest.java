package com.veronicadavichi.mcprestbridge.mcp.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.LongFunction;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** 007 RT2: Redis pub/sub invalidation reaches every instance, like ConfigCache. */
@Testcontainers
class McpBundleManagerRedisTest {

    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7.4-alpine")
            .withExposedPorts(6379);

    private LettuceConnectionFactory connectionFactory;
    private StringRedisTemplate redis;
    private final List<McpBundleManager> managers = new ArrayList<>();

    @BeforeEach
    void setUp() {
        connectionFactory = new LettuceConnectionFactory(REDIS.getHost(), REDIS.getMappedPort(6379));
        connectionFactory.afterPropertiesSet();
        connectionFactory.start();
        redis = new StringRedisTemplate(connectionFactory);
    }

    @AfterEach
    void tearDown() {
        for (McpBundleManager manager : managers) {
            manager.destroy();
        }
        if (connectionFactory != null) {
            connectionFactory.destroy();
        }
    }

    @Test
    void broadcastEvictsOnlyTheTargetTenantAndGlobalZeroEvictsEveryone() throws Exception {
        AtomicInteger loads1 = new AtomicInteger();
        AtomicInteger loads2 = new AtomicInteger();
        McpBundleManager subscriber = manager(tenantId -> {
            loads1.incrementAndGet();
            return TenantMcpBundle.empty(tenantId);
        });
        McpBundleManager publisher = manager(tenantId -> {
            loads2.incrementAndGet();
            return TenantMcpBundle.empty(tenantId);
        });

        subscriber.get(1L);
        subscriber.get(2L);
        assertThat(loads1).hasValue(2);

        waitUntil(() -> {
            publisher.publishInvalidation(1L);
            subscriber.get(1L);
            return loads1.get() >= 3;
        }, 5_000);
        subscriber.get(2L);
        assertThat(loads1).as("tenant 2 stays cached after tenant 1 invalidation").hasValue(3);

        waitUntil(() -> {
            publisher.publishInvalidation(0L);
            subscriber.get(1L);
            subscriber.get(2L);
            return loads1.get() >= 5;
        }, 5_000);

        // Local invalidation of the publisher is immediate and does not depend on the listener.
        publisher.get(5L);
        int before = loads2.get();
        publisher.invalidateAndBroadcast(5L);
        publisher.get(5L);
        assertThat(loads2).hasValue(before + 1);
    }

    private McpBundleManager manager(LongFunction<TenantMcpBundle> loader) {
        McpBundleManager manager = new McpBundleManager(
                loader, Clock.systemUTC(), redis, Duration.ofSeconds(60));
        manager.afterPropertiesSet();
        managers.add(manager);
        return manager;
    }

    private static void waitUntil(BooleanSupplier condition, long timeoutMillis) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofMillis(timeoutMillis).toNanos();
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(50);
        }
        assertThat(condition.getAsBoolean()).isTrue();
    }
}
