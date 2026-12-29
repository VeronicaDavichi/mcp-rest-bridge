package com.veronicadavichi.mcprestbridge.it;

import static org.assertj.core.api.Assertions.assertThat;

import com.veronicadavichi.mcprestbridge.mcp.session.DbMcpSessionStore;
import com.veronicadavichi.mcprestbridge.mcp.session.MemoryMcpSessionStore;
import com.veronicadavichi.mcprestbridge.mcp.session.RedisMcpSessionStore;
import com.veronicadavichi.mcprestbridge.mcp.session.SessionRecord;
import com.veronicadavichi.mcprestbridge.mcp.session.mapper.McpSessionMapper;
import com.veronicadavichi.mcprestbridge.support.AbstractIntegrationTest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;

/** Exercises all three MCP_SESSION_STORE implementations (M9) directly. */
class McpSessionStoreIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private StringRedisTemplate redis;

    @Autowired
    private Clock clock;

    @Autowired
    private McpSessionMapper sessionMapper;

    @BeforeEach
    void clean() {
        jdbc().update("DELETE FROM mcp_session");
        redis.delete(redis.keys("mcp:session:*"));
    }

    @Test
    void memoryRedisAndDbStoresShareCrudAndSlidingExpirySemantics() {
        Instant now = clock.instant();
        SessionRecord base = new SessionRecord(
                "sid-base", 1L, 7L, 9L, "SSE", "2024-11-05", now, now, now.plus(Duration.ofMinutes(30)));
        exercise("memory", new MemoryMcpSessionStore(clock), base, now);
        exercise("redis", new RedisMcpSessionStore(redis, clock), withId(base, "sid-redis"), now);
        exercise("db", new DbMcpSessionStore(sessionMapper, clock), withId(base, "sid-db"), now);
    }

    private void exercise(String mode, com.veronicadavichi.mcprestbridge.mcp.session.McpSessionStore store,
                          SessionRecord base, Instant now) {
        String id = base.sessionId();
        store.save(base);
        SessionRecord found = store.find(id);
        assertThat(found).as(mode + " find").isNotNull();
        assertThat(found.sessionId()).isEqualTo(id);
        assertThat(found.tenantId()).isEqualTo(1L);
        assertThat(found.tokenId()).isEqualTo(9L);
        assertThat(found.negotiatedVersion()).isEqualTo("2024-11-05");
        if (!"db".equals(mode)) {
            assertThat(found.userId()).isEqualTo(7L);
        }
        if ("redis".equals(mode)) {
            assertThat(redis.hasKey(RedisMcpSessionStore.KEY_PREFIX + id)).isTrue();
            Long ttl = redis.getExpire(RedisMcpSessionStore.KEY_PREFIX + id);
            assertThat(ttl).isBetween(1700L, 1800L);
        }
        if ("db".equals(mode)) {
            assertThat(jdbc().queryForObject(
                    "SELECT COUNT(*) FROM mcp_session WHERE session_id = ?", Integer.class, id)).isEqualTo(1);
        }

        // Sliding TTL: touching 10 minutes later extends expiresAt by another 30 minutes from now.
        // DATETIME(3)/TIMESTAMPTZ(3) keep milliseconds; truncate so all three stores agree.
        Instant touchedAt = now.plus(Duration.ofMinutes(10)).truncatedTo(ChronoUnit.MILLIS);
        SessionRecord touched = base.touched(touchedAt);
        store.save(touched);
        SessionRecord reloaded = store.find(id);
        assertThat(reloaded.lastSeenAt()).isEqualTo(touchedAt);
        assertThat(reloaded.expiresAt()).isEqualTo(touchedAt.plus(Duration.ofMinutes(30)));
        if ("db".equals(mode)) {
            assertThat(jdbc().queryForObject(
                    "SELECT last_seen_at FROM mcp_session WHERE session_id = ?",
                    java.sql.Timestamp.class, id).toInstant()).isEqualTo(touchedAt);
        }

        // An expired record is treated as missing (and the DB row is removed).
        SessionRecord expired = new SessionRecord(
                id, 1L, 7L, 9L, "SSE", "2024-11-05", now, now, now.minusSeconds(1));
        store.save(expired);
        assertThat(store.find(id)).as(mode + " expired").isNull();
        if ("db".equals(mode)) {
            assertThat(jdbc().queryForObject(
                    "SELECT COUNT(*) FROM mcp_session WHERE session_id = ?", Integer.class, id)).isZero();
        }

        // Delete is idempotent.
        store.delete(id);
        store.delete(id);
        assertThat(store.find(id)).isNull();
        assertThat(store.mode()).isEqualTo(mode);
    }

    private static SessionRecord withId(SessionRecord record, String id) {
        return new SessionRecord(
                id, record.tenantId(), record.userId(), record.tokenId(), record.transport(),
                record.negotiatedVersion(), record.createdAt(), record.lastSeenAt(), record.expiresAt());
    }
}
