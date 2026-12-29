package com.veronicadavichi.mcprestbridge.infra.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.jdbc.core.JdbcTemplate;

class ReadinessServiceTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final Flyway flyway = mock(Flyway.class);
    private final ReadinessService service = new ReadinessService(jdbc, redis, flyway);

    private void allUp() {
        when(jdbc.queryForObject("SELECT 1", Integer.class)).thenReturn(1);
        when(redis.execute(any(RedisCallback.class))).thenReturn("PONG");
    }

    @Test
    void healthIsProcessOnlyAndReadyReportsAllThreeChecksUp() {
        allUp();
        assertThat(service.health()).containsExactlyEntriesOf(java.util.Map.of("status", "UP"));
        ReadinessService.CheckResult result = service.check();
        assertThat(result.up()).isTrue();
        assertThat(result.checks()).containsExactly(
                java.util.Map.entry("db", "UP"),
                java.util.Map.entry("redis", "UP"),
                java.util.Map.entry("flyway", "UP"));
    }

    @Test
    void healthStaysUpWhenEveryDependencyIsDownAndReadinessIsDown() {
        when(jdbc.queryForObject("SELECT 1", Integer.class))
                .thenThrow(new CannotGetJdbcConnectionException("db down"));
        when(redis.execute(any(RedisCallback.class)))
                .thenThrow(new RedisConnectionFailureException("redis down"));
        doThrow(new FlywayException("flyway mismatch")).when(flyway).validate();

        assertThat(service.health()).containsEntry("status", "UP");
        ReadinessService.CheckResult result = service.check();
        assertThat(result.up()).isFalse();
        assertThat(result.checks()).containsExactly(
                java.util.Map.entry("db", "DOWN"),
                java.util.Map.entry("redis", "DOWN"),
                java.util.Map.entry("flyway", "DOWN"));
    }

    @Test
    void databaseFailureAloneMakesReadinessDownWhileOtherChecksStayUp() {
        allUp();
        when(jdbc.queryForObject("SELECT 1", Integer.class))
                .thenThrow(new CannotGetJdbcConnectionException("db down"));

        ReadinessService.CheckResult result = service.check();
        assertThat(result.up()).isFalse();
        assertThat(result.checks()).containsExactly(
                java.util.Map.entry("db", "DOWN"),
                java.util.Map.entry("redis", "UP"),
                java.util.Map.entry("flyway", "UP"));
    }

    @Test
    void redisFailureOrUnexpectedPingResponseMakesReadinessDown() {
        allUp();
        when(redis.execute(any(RedisCallback.class)))
                .thenThrow(new RedisConnectionFailureException("redis down"));
        ReadinessService.CheckResult down = service.check();
        assertThat(down.up()).isFalse();
        assertThat(down.checks()).containsEntry("redis", "DOWN").containsEntry("db", "UP");

        when(redis.execute(any(RedisCallback.class))).thenReturn("NOT-PONG");
        ReadinessService.CheckResult wrong = service.check();
        assertThat(wrong.up()).isFalse();
        assertThat(wrong.checks()).containsEntry("redis", "DOWN");
    }

    @Test
    void flywayValidationFailureAloneMakesReadinessDown() {
        allUp();
        doThrow(new FlywayException("checksum mismatch")).when(flyway).validate();

        ReadinessService.CheckResult result = service.check();
        assertThat(result.up()).isFalse();
        assertThat(result.checks()).containsExactly(
                java.util.Map.entry("db", "UP"),
                java.util.Map.entry("redis", "UP"),
                java.util.Map.entry("flyway", "DOWN"));
    }
}
