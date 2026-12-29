package com.veronicadavichi.mcprestbridge.mcp.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongFunction;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Unit tests for 007 RT2 bundle caching, TTL, invalidation and after-commit hooks. */
class McpBundleManagerTest {

    @AfterEach
    void clearTxState() {
        TransactionSynchronizationManager.setActualTransactionActive(false);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void cachesPerTenantForSixtySecondsThenReloads() {
        MutableClock clock = new MutableClock(Instant.parse("2026-01-01T00:00:00Z"));
        AtomicInteger loads = new AtomicInteger();
        McpBundleManager manager = new McpBundleManager(
                tenantId -> {
                    loads.incrementAndGet();
                    return TenantMcpBundle.empty(tenantId);
                }, clock, null, Duration.ofSeconds(60));

        TenantMcpBundle first = manager.get(1L);
        assertThat(first.tenantId()).isEqualTo(1L);
        assertThat(manager.get(1L)).isSameAs(first);
        assertThat(loads).hasValue(1);

        assertThat(manager.get(2L).tenantId()).isEqualTo(2L);
        assertThat(loads).hasValue(2);

        clock.advance(Duration.ofSeconds(59));
        assertThat(manager.get(1L)).isSameAs(first);
        assertThat(loads).hasValue(2);

        clock.advance(Duration.ofSeconds(1));
        assertThat(manager.get(1L)).isNotSameAs(first);
        assertThat(loads).hasValue(3);
        assertThatThrownBy(() -> manager.get(0L)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void localInvalidationTargetsOneTenantAndZeroClearsAll() {
        MutableClock clock = new MutableClock(Instant.parse("2026-01-01T00:00:00Z"));
        AtomicInteger loads = new AtomicInteger();
        McpBundleManager manager = new McpBundleManager(
                tenantId -> {
                    loads.incrementAndGet();
                    return TenantMcpBundle.empty(tenantId);
                }, clock, null, Duration.ofSeconds(60));

        manager.get(1L);
        manager.get(2L);
        assertThat(loads).hasValue(2);

        manager.invalidate(1L);
        manager.get(1L);
        manager.get(2L);
        assertThat(loads).hasValue(3);

        manager.invalidate(0L);
        manager.get(1L);
        manager.get(2L);
        assertThat(loads).hasValue(5);
        assertThatThrownBy(() -> manager.invalidate(-1L)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void publishWithoutRedisIsNoOpAndBroadcastStillEvictsLocally() {
        MutableClock clock = new MutableClock(Instant.parse("2026-01-01T00:00:00Z"));
        AtomicInteger loads = new AtomicInteger();
        McpBundleManager manager = new McpBundleManager(
                tenantId -> {
                    loads.incrementAndGet();
                    return TenantMcpBundle.empty(tenantId);
                }, clock, null, Duration.ofSeconds(60));

        assertThat(manager.publishInvalidation(1L)).isFalse();
        manager.get(1L);
        assertThat(loads).hasValue(1);
        manager.invalidateAndBroadcast(1L);
        manager.get(1L);
        assertThat(loads).hasValue(2);
    }

    @Test
    void invalidateAfterCommitIsDeferredUntilTheTransactionCommits() {
        MutableClock clock = new MutableClock(Instant.parse("2026-01-01T00:00:00Z"));
        AtomicInteger loads = new AtomicInteger();
        McpBundleManager manager = new McpBundleManager(
                tenantId -> {
                    loads.incrementAndGet();
                    return TenantMcpBundle.empty(tenantId);
                }, clock, null, Duration.ofSeconds(60));

        manager.get(1L);
        assertThat(loads).hasValue(1);
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            manager.invalidateAfterCommit(1L);
            manager.get(1L);
            assertThat(loads).as("still cached before commit").hasValue(1);

            List<TransactionSynchronization> synchronizations =
                    TransactionSynchronizationManager.getSynchronizations();
            assertThat(synchronizations).hasSize(1);
            synchronizations.forEach(TransactionSynchronization::afterCommit);
            manager.get(1L);
            assertThat(loads).as("rebuilt after commit").hasValue(2);
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(false);
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void invalidationOutsideATransactionRunsImmediately() {
        MutableClock clock = new MutableClock(Instant.parse("2026-01-01T00:00:00Z"));
        AtomicInteger loads = new AtomicInteger();
        LongFunction<TenantMcpBundle> loader = tenantId -> {
            loads.incrementAndGet();
            return TenantMcpBundle.empty(tenantId);
        };
        McpBundleManager manager = new McpBundleManager(loader, clock, null, Duration.ofSeconds(60));

        manager.get(1L);
        manager.invalidateAfterCommit(1L);
        manager.get(1L);
        assertThat(loads).hasValue(2);
    }

    private static final class MutableClock extends Clock {

        private Instant instant;

        private MutableClock(Instant instant) {
            this.instant = instant;
        }

        void advance(Duration duration) {
            instant = instant.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }
}
