package com.veronicadavichi.mcprestbridge.infra.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;
import com.veronicadavichi.mcprestbridge.support.TestEnv;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.support.StaticApplicationContext;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class WorkerLeaseRedisTest {

    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7.4-alpine").withExposedPorts(6379);

    @TempDir
    Path storageRoot;

    private LettuceConnectionFactory connectionFactory;
    private StringRedisTemplate redis;

    @BeforeEach
    void setUp() {
        connectionFactory = new LettuceConnectionFactory(REDIS.getHost(), REDIS.getMappedPort(6379));
        connectionFactory.afterPropertiesSet();
        connectionFactory.start();
        redis = new StringRedisTemplate(connectionFactory);
    }

    @AfterEach
    void tearDown() {
        if (connectionFactory != null) {
            connectionFactory.destroy();
        }
    }

    @Test
    void secondLeaseWithSameWorkerIdIsRejected() {
        AtomicBoolean firstLost = new AtomicBoolean();
        WorkerLease first = new WorkerLease(redis, 9, () -> firstLost.set(true));
        first.acquire();
        try {
            assertThat(redis.hasKey("mcp:worker:9")).isTrue();
            assertThat(redis.getExpire("mcp:worker:9")).isBetween(1L, 30L);
            WorkerLease second = new WorkerLease(redis, 9, () -> { });
            assertThatThrownBy(second::acquire)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("SNOWFLAKE_WORKER_ID 9 is already in use");
            assertThat(firstLost).isFalse();
        } finally {
            first.close();
        }
        assertThat(redis.hasKey("mcp:worker:9")).isFalse();
    }

    @Test
    void renewalFailsWhenLeaseKeyIsTakenOver() {
        AtomicBoolean lost = new AtomicBoolean();
        WorkerLease lease = new WorkerLease(redis, 8, () -> lost.set(true));
        lease.acquire();
        try {
            assertThat(lease.renewNow()).isTrue();
            redis.opsForValue().set(lease.key(), "another-owner");
            assertThat(lease.renewNow()).isFalse();
            assertThat(lost).isTrue();
            assertThat(lease.isLost()).isTrue();
        } finally {
            lease.close();
        }
        assertThat(redis.opsForValue().get("mcp:worker:8")).isEqualTo("another-owner");
    }

    @Test
    void backgroundRenewalStopsTheLeaseWhenTheKeyDisappears() throws Exception {
        AtomicBoolean lost = new AtomicBoolean();
        try (WorkerLease lease = new WorkerLease(
                redis, 7, () -> lost.set(true), Duration.ofMillis(600), Duration.ofMillis(50))) {
            lease.acquire();
            lease.start();
            redis.delete(lease.key());
            long deadline = System.nanoTime() + Duration.ofSeconds(3).toNanos();
            while (!lost.get() && System.nanoTime() < deadline) {
                Thread.sleep(25);
            }
            assertThat(lost).isTrue();
        }
        assertThat(redis.hasKey("mcp:worker:7")).isFalse();
    }

    @Test
    void secondLifecycleCannotStartWithTheSameWorkerId() {
        var guard = TestEnv.guard(
                "mysql",
                "jdbc:mysql://localhost:3306/mcp_bridge?connectionTimeZone=UTC",
                "mcpbridge",
                "test-password",
                storageRoot);
        WorkerLease first = new WorkerLease(redis, guard.properties().snowflakeWorkerId(), () -> { });
        first.acquire();
        try {
            WorkerLeaseLifecycle second = new WorkerLeaseLifecycle(guard, redis, new StaticApplicationContext());
            assertThatThrownBy(second::afterPropertiesSet)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("SNOWFLAKE_WORKER_ID 1 is already in use");
        } finally {
            first.close();
        }
    }
}
