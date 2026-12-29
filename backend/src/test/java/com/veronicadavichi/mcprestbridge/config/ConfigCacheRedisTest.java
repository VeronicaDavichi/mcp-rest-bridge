package com.veronicadavichi.mcprestbridge.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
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

@Testcontainers
class ConfigCacheRedisTest {

    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7.4-alpine")
            .withExposedPorts(6379);

    private LettuceConnectionFactory connectionFactory;
    private StringRedisTemplate redis;
    private final List<ConfigCache> caches = new ArrayList<>();

    @BeforeEach
    void setUp() {
        connectionFactory = new LettuceConnectionFactory(REDIS.getHost(), REDIS.getMappedPort(6379));
        connectionFactory.afterPropertiesSet();
        connectionFactory.start();
        redis = new StringRedisTemplate(connectionFactory);
    }

    @AfterEach
    void tearDown() {
        for (ConfigCache cache : caches) {
            cache.destroy();
        }
        if (connectionFactory != null) {
            connectionFactory.destroy();
        }
    }

    @Test
    void broadcastEvictsOnlyTheTargetTenantAndGlobalZeroEvictsEveryone() throws Exception {
        ConfigCache subscriber = cache();
        ConfigCache publisher = cache();

        AtomicInteger loads1 = new AtomicInteger();
        AtomicInteger loads2 = new AtomicInteger();
        LongFunction<Map<String, String>> loader1 =
                tenantId -> Map.of("value", "t1-" + loads1.incrementAndGet());
        LongFunction<Map<String, String>> loader2 =
                tenantId -> Map.of("value", "t2-" + loads2.incrementAndGet());

        subscriber.getOrLoad(1L, loader1);
        subscriber.getOrLoad(2L, loader2);
        assertThat(loads1).hasValue(1);
        assertThat(loads2).hasValue(1);

        waitUntil(() -> {
            publisher.publishInvalidation(1L);
            subscriber.getOrLoad(1L, loader1);
            return loads1.get() >= 2;
        }, 5_000);
        subscriber.getOrLoad(2L, loader2);
        assertThat(loads2).as("tenant 2 stays cached after tenant 1 invalidation").hasValue(1);

        waitUntil(() -> {
            publisher.publishInvalidation(0L);
            subscriber.getOrLoad(1L, loader1);
            subscriber.getOrLoad(2L, loader2);
            return loads1.get() >= 3 && loads2.get() >= 2;
        }, 5_000);

        Map<String, String> locallyCached = publisher.getOrLoad(5L, tenantId -> Map.of("value", "old"));
        assertThat(locallyCached).containsEntry("value", "old");
        publisher.invalidateAndBroadcast(5L);
        assertThat(publisher.getOrLoad(5L, tenantId -> Map.of("value", "new")))
                .containsEntry("value", "new");
    }

    private ConfigCache cache() {
        ConfigCache cache = new ConfigCache(Clock.systemUTC(), redis);
        cache.afterPropertiesSet();
        caches.add(cache);
        return cache;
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
