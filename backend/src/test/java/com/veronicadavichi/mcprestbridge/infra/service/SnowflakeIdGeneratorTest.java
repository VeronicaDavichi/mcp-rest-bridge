package com.veronicadavichi.mcprestbridge.infra.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import com.veronicadavichi.mcprestbridge.infra.util.ClockGuard;
import com.veronicadavichi.mcprestbridge.infra.util.ClockMovedBackwardsException;

class SnowflakeIdGeneratorTest {

    @Test
    void encodesTimestampWorkerAndSequenceInTheDocumentedBits() {
        long base = SnowflakeIdGenerator.EPOCH_MILLIS + 1_000L;
        MutableClock clock = new MutableClock(base);
        SnowflakeIdGenerator generator = new SnowflakeIdGenerator(new ClockGuard(clock), 5);

        long first = generator.nextId();
        long second = generator.nextId();

        assertThat(first).isNotEqualTo(second).isLessThan(second);
        assertThat((first >> SnowflakeIdGenerator.TIMESTAMP_SHIFT) + SnowflakeIdGenerator.EPOCH_MILLIS)
                .isEqualTo(base);
        assertThat((first >> SnowflakeIdGenerator.WORKER_ID_SHIFT) & SnowflakeIdGenerator.MAX_WORKER_ID)
                .isEqualTo(5);
        assertThat(first & SnowflakeIdGenerator.SEQUENCE_MASK).isZero();
        assertThat(second & SnowflakeIdGenerator.SEQUENCE_MASK).isEqualTo(1);
        assertThat(first >> SnowflakeIdGenerator.TIMESTAMP_SHIFT).isEqualTo(1_000L);
    }

    @Test
    void sequenceResetsOnTheNextMillisecondAndIdsStayMonotonic() {
        MutableClock clock = new MutableClock(SnowflakeIdGenerator.EPOCH_MILLIS + 5_000L);
        SnowflakeIdGenerator generator = new SnowflakeIdGenerator(new ClockGuard(clock), 31);
        long first = generator.nextId();
        long second = generator.nextId();
        clock.advance(1);
        long third = generator.nextId();

        assertThat(second).isGreaterThan(first);
        assertThat(third).isGreaterThan(second);
        assertThat(third & SnowflakeIdGenerator.SEQUENCE_MASK).isZero();
        assertThat((third >> SnowflakeIdGenerator.WORKER_ID_SHIFT) & SnowflakeIdGenerator.MAX_WORKER_ID)
                .isEqualTo(31);
    }

    @Test
    void rollbackBeyondToleranceThrowsAndSmallRollbackIsAbsorbed() {
        MutableClock clock = new MutableClock(SnowflakeIdGenerator.EPOCH_MILLIS + 10_000L);
        SnowflakeIdGenerator generator = new SnowflakeIdGenerator(new ClockGuard(clock), 1);
        long before = generator.nextId();

        clock.set(clock.millis() - 5);
        long absorbed = generator.nextId();
        assertThat(absorbed).isGreaterThan(before);

        clock.set(clock.millis() - 6);
        assertThatThrownBy(generator::nextId).isInstanceOf(ClockMovedBackwardsException.class);
    }

    @Test
    void implementsMybatisIdentifierGeneratorContract() {
        MutableClock clock = new MutableClock(SnowflakeIdGenerator.EPOCH_MILLIS + 20_000L);
        SnowflakeIdGenerator generator = new SnowflakeIdGenerator(new ClockGuard(clock), 0);
        Number id = generator.nextId(new Object());
        assertThat(id).isInstanceOf(Long.class);
        assertThat(((Long) id) >> SnowflakeIdGenerator.TIMESTAMP_SHIFT).isEqualTo(20_000L);
    }

    @Test
    void rejectsOutOfRangeWorkerIds() {
        assertThatThrownBy(() -> new SnowflakeIdGenerator(new ClockGuard(Clock.systemUTC()), -1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new SnowflakeIdGenerator(new ClockGuard(Clock.systemUTC()), 32))
                .isInstanceOf(IllegalArgumentException.class);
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
