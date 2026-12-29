package com.veronicadavichi.mcprestbridge.mcp.admin;

import java.time.Clock;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * Fixed-window, per-token limiter (AD15): write 60/min, read 300/min,
 * tool.test 20/min. Key: {@code mcp:agent:rl:{tokenId}:{class}:{epochMinute}}.
 */
@Component
public class AdminMcpRateLimiter {

    private static final Logger log = LoggerFactory.getLogger(AdminMcpRateLimiter.class);
    private static final long WINDOW_MS = 60_000L;

    private final StringRedisTemplate redis;
    private final Clock clock;

    public AdminMcpRateLimiter(StringRedisTemplate redis, Clock clock) {
        this.redis = redis;
        this.clock = clock;
    }

    public Decision check(long tokenId, String toolName) {
        String rateClass = AdminMcpTools.rateClass(toolName);
        if (rateClass == null) {
            return Decision.allowed();
        }
        int limit = switch (rateClass) {
            case "write" -> 60;
            case "test" -> 20;
            default -> 300;
        };
        long nowMs = clock.millis();
        long minute = nowMs / WINDOW_MS;
        long retryAfterMs = WINDOW_MS - (nowMs % WINDOW_MS);
        String key = "mcp:agent:rl:" + tokenId + ":" + rateClass + ":" + minute;
        try {
            Long count = redis.opsForValue().increment(key);
            if (count != null && count == 1L) {
                redis.expire(key, Duration.ofSeconds(120));
            }
            if (count != null && count > limit) {
                return new Decision(true, retryAfterMs);
            }
            return Decision.allowed();
        } catch (RuntimeException ex) {
            log.warn("Agent rate limiter unavailable; allowing call ({}): {}", rateClass,
                    ex.getClass().getSimpleName());
            return Decision.allowed();
        }
    }

    public record Decision(boolean limited, long retryAfterMs) {

        static Decision allowed() {
            return new Decision(false, 0L);
        }
    }
}
