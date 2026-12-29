package com.veronicadavichi.mcprestbridge.infra.util;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import com.veronicadavichi.mcprestbridge.infra.service.ClockStartupValidator;

class ClockGuardTest {

    @Test
    void returnsMonotonicTimestampsAndAbsorbsSmallRollbacks() {
        MutableClock clock = new MutableClock(1_000_000L);
        ClockGuard guard = new ClockGuard(clock);

        assertThat(guard.now()).isEqualTo(1_000_000L);
        clock.advance(10);
        assertThat(guard.now()).isEqualTo(1_000_010L);

        clock.set(1_000_005L);
        assertThat(guard.now()).isEqualTo(1_000_010L);

        clock.set(1_000_011L);
        assertThat(guard.now()).isEqualTo(1_000_011L);
    }

    @Test
    void rejectsRollbackGreaterThanFiveMilliseconds() {
        MutableClock clock = new MutableClock(2_000_000L);
        ClockGuard guard = new ClockGuard(clock);
        guard.now();

        clock.set(1_999_994L);

        assertThatThrownBy(guard::now)
                .isInstanceOf(ClockMovedBackwardsException.class)
                .hasMessageContaining("Clock moved backwards");
    }

    @Test
    void startupValidationRejectsAClockMovedBackwards() {
        MutableClock clock = new MutableClock(3_000_000L);
        ClockGuard guard = new ClockGuard(clock);
        clock.set(2_999_994L);

        assertThatThrownBy(() -> new ClockStartupValidator(guard).afterPropertiesSet())
                .isInstanceOf(ClockMovedBackwardsException.class);
    }

    private static final class MutableClock extends Clock {

        private long millis;

        private MutableClock(long millis) {
            this.millis = millis;
        }

        void set(long millis) {
            this.millis = millis;
        }

        void advance(long deltaMillis) {
            this.millis += deltaMillis;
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
            return Instant.ofEpochMilli(millis);
        }

        @Override
        public long millis() {
            return millis;
        }
    }
}
