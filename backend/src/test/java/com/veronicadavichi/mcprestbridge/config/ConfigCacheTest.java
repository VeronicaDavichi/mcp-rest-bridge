package com.veronicadavichi.mcprestbridge.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class ConfigCacheTest {

    @Test
    void cachesPerTenantForSixtySecondsThenReloads() {
        MutableClock clock = new MutableClock(Instant.parse("2026-01-01T00:00:00Z"));
        ConfigCache cache = new ConfigCache(clock, null);
        AtomicInteger loads = new AtomicInteger();

        Map<String, String> first = cache.getOrLoad(1L,
                tenantId -> Map.of("k", "v" + loads.incrementAndGet()));
        assertThat(first).containsExactlyEntriesOf(Map.of("k", "v1"));
        assertThat(cache.getOrLoad(1L, tenantId -> Map.of("k", "v" + loads.incrementAndGet())))
                .isEqualTo(first);
        assertThat(loads).hasValue(1);

        assertThat(cache.getOrLoad(2L, tenantId -> Map.of("k", "v" + loads.incrementAndGet())))
                .containsEntry("k", "v2");
        assertThat(loads).hasValue(2);
        assertThatThrownBy(() -> first.put("another", "value"))
                .isInstanceOf(UnsupportedOperationException.class);

        clock.advance(Duration.ofSeconds(59));
        assertThat(cache.getOrLoad(1L, tenantId -> Map.of("k", "v" + loads.incrementAndGet())))
                .containsEntry("k", "v1");
        assertThat(loads).hasValue(2);

        clock.advance(Duration.ofSeconds(1));
        assertThat(cache.getOrLoad(1L, tenantId -> Map.of("k", "v" + loads.incrementAndGet())))
                .containsEntry("k", "v3");
        assertThat(loads).hasValue(3);
    }

    @Test
    void localInvalidationTargetsOneTenantAndZeroClearsAll() {
        MutableClock clock = new MutableClock(Instant.parse("2026-01-01T00:00:00Z"));
        ConfigCache cache = new ConfigCache(clock, null);
        AtomicInteger loads = new AtomicInteger();

        cache.getOrLoad(1L, tenantId -> Map.of("k", "v" + loads.incrementAndGet()));
        cache.getOrLoad(2L, tenantId -> Map.of("k", "v" + loads.incrementAndGet()));
        assertThat(loads).hasValue(2);

        cache.invalidate(1L);
        cache.getOrLoad(1L, tenantId -> Map.of("k", "v" + loads.incrementAndGet()));
        cache.getOrLoad(2L, tenantId -> Map.of("k", "v" + loads.incrementAndGet()));
        assertThat(loads).hasValue(3);

        cache.invalidate(0L);
        cache.getOrLoad(1L, tenantId -> Map.of("k", "v" + loads.incrementAndGet()));
        cache.getOrLoad(2L, tenantId -> Map.of("k", "v" + loads.incrementAndGet()));
        assertThat(loads).hasValue(5);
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
