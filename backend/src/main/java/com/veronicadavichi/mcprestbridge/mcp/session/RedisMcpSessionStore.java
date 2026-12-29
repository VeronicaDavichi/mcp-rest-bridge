package com.veronicadavichi.mcprestbridge.mcp.session;

import com.veronicadavichi.mcprestbridge.config.JacksonConfig;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import tools.jackson.databind.json.JsonMapper;

public class RedisMcpSessionStore implements McpSessionStore {

    public static final String KEY_PREFIX = "mcp:session:";
    private static final Logger log = LoggerFactory.getLogger(RedisMcpSessionStore.class);
    private static final JsonMapper JSON = JacksonConfig.mapperForTests();

    private final StringRedisTemplate redis;
    private final Clock clock;

    public RedisMcpSessionStore(StringRedisTemplate redis, Clock clock) {
        this.redis = redis;
        this.clock = clock;
    }

    @Override
    public void save(SessionRecord record) {
        Duration remaining = Duration.between(clock.instant(), record.expiresAt());
        if (remaining.isNegative() || remaining.isZero()) {
            delete(record.sessionId());
            return;
        }
        redis.opsForValue().set(KEY_PREFIX + record.sessionId(),
                JSON.writeValueAsString(record), remaining);
    }

    @Override
    public SessionRecord find(String sessionId) {
        String value = redis.opsForValue().get(KEY_PREFIX + sessionId);
        if (value == null) {
            return null;
        }
        try {
            SessionRecord record = JSON.readValue(value, SessionRecord.class);
            if (record.expired(clock.instant())) {
                delete(sessionId);
                return null;
            }
            return record;
        } catch (RuntimeException ex) {
            log.warn("Ignoring malformed SSE session record");
            delete(sessionId);
            return null;
        }
    }

    @Override
    public void delete(String sessionId) {
        redis.delete(KEY_PREFIX + sessionId);
    }

    @Override
    public String mode() {
        return "redis";
    }
}
