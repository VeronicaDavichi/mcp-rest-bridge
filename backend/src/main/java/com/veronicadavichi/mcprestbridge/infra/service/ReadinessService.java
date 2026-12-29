package com.veronicadavichi.mcprestbridge.infra.service;

import java.util.LinkedHashMap;
import java.util.Map;
import org.flywaydb.core.Flyway;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * 012 O6: liveness never touches dependencies; readiness probes DB (SELECT 1),
 * Redis (PING) and Flyway validation. Only UP/DOWN is exposed, never exception
 * messages or connection details.
 */
@Service
public class ReadinessService {

    private static final Logger log = LoggerFactory.getLogger(ReadinessService.class);

    private final JdbcTemplate jdbcTemplate;
    private final StringRedisTemplate redis;
    private final Flyway flyway;

    public ReadinessService(JdbcTemplate jdbcTemplate, StringRedisTemplate redis, Flyway flyway) {
        this.jdbcTemplate = jdbcTemplate;
        this.redis = redis;
        this.flyway = flyway;
    }

    public Map<String, Object> health() {
        return Map.of("status", "UP");
    }

    public CheckResult check() {
        LinkedHashMap<String, String> checks = new LinkedHashMap<>();
        boolean db = probe(checks, "db",
                () -> jdbcTemplate.queryForObject("SELECT 1", Integer.class));
        boolean redisUp = probe(checks, "redis", () -> {
            String pong = redis.execute((RedisCallback<String>) connection -> connection.ping());
            if (pong == null || !"PONG".equalsIgnoreCase(pong)) {
                throw new IllegalStateException("unexpected PING response");
            }
        });
        boolean flywayUp = probe(checks, "flyway", flyway::validate);
        return new CheckResult(db && redisUp && flywayUp, checks);
    }

    private static boolean probe(Map<String, String> checks, String name, Runnable action) {
        try {
            action.run();
            checks.put(name, "UP");
            return true;
        } catch (RuntimeException ex) {
            checks.put(name, "DOWN");
            log.warn("Readiness check {} failed: {}", name, ex.getClass().getSimpleName());
            return false;
        }
    }

    public record CheckResult(boolean up, Map<String, String> checks) {
    }
}
