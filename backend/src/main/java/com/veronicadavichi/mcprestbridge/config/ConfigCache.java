package com.veronicadavichi.mcprestbridge.config;

import com.veronicadavichi.mcprestbridge.common.LogSanitizer;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongFunction;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Per-tenant effective-configuration cache. Values are loaded by the caller
 * (ConfigService owns the TENANT &gt; GLOBAL &gt; default resolution) and kept
 * for 60 seconds. Changes are broadcast on Redis so other instances evict
 * immediately instead of serving stale values for a full TTL.
 */
@Component
public class ConfigCache implements InitializingBean, DisposableBean {

    public static final String INVALIDATION_CHANNEL = "mcp:config:invalidate";
    public static final Duration DEFAULT_TTL = Duration.ofSeconds(60);

    private static final Logger log = LoggerFactory.getLogger(ConfigCache.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final long LISTEN_WAIT_NANOS = Duration.ofSeconds(5).toNanos();

    private final Clock clock;
    private final StringRedisTemplate redis;
    private final Duration ttl;
    private final ConcurrentHashMap<Long, CacheEntry> entries = new ConcurrentHashMap<>();
    private RedisMessageListenerContainer listenerContainer;

    @Autowired
    public ConfigCache(Clock clock, StringRedisTemplate redis) {
        this(clock, redis, DEFAULT_TTL);
    }

    ConfigCache(Clock clock, StringRedisTemplate redis, Duration ttl) {
        this.clock = Objects.requireNonNull(clock, "clock");
        this.redis = redis;
        if (ttl == null || ttl.isZero() || ttl.isNegative()) {
            throw new IllegalArgumentException("ConfigCache TTL must be positive");
        }
        this.ttl = ttl;
    }

    @Override
    public void afterPropertiesSet() {
        if (redis == null) {
            return;
        }
        RedisMessageListenerContainer container = new RedisMessageListenerContainer();
        container.setConnectionFactory(redis.getConnectionFactory());
        container.setBeanName("mcp-config-cache-listener");
        MessageListener listener = this::onMessage;
        container.addMessageListener(listener, new ChannelTopic(INVALIDATION_CHANNEL));
        container.afterPropertiesSet();
        container.start();
        this.listenerContainer = container;
        awaitListening(container);
    }

    private void awaitListening(RedisMessageListenerContainer container) {
        long deadline = System.nanoTime() + LISTEN_WAIT_NANOS;
        while (!container.isListening() && System.nanoTime() < deadline) {
            try {
                Thread.sleep(20L);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        if (!container.isListening()) {
            log.warn("Config invalidation listener is not yet subscribed; the 60s TTL remains as fallback");
        }
    }

    @Override
    public void destroy() {
        if (listenerContainer == null) {
            return;
        }
        try {
            listenerContainer.stop();
            listenerContainer.destroy();
        } catch (Exception ex) {
            log.warn("Failed to stop config invalidation listener: {}", LogSanitizer.sanitize(ex.getMessage()));
        } finally {
            listenerContainer = null;
        }
    }

    /**
     * Returns the cached effective values for a tenant, loading them on a miss
     * or after the TTL expires.
     */
    public Map<String, String> getOrLoad(long tenantId, LongFunction<Map<String, String>> loader) {
        if (tenantId <= 0) {
            throw new IllegalArgumentException("tenantId must be positive");
        }
        Objects.requireNonNull(loader, "loader");
        long now = clock.millis();
        CacheEntry entry = entries.compute(tenantId, (key, current) -> {
            if (current != null && !current.isExpired(now, ttl)) {
                return current;
            }
            Map<String, String> loaded = Objects.requireNonNull(
                    loader.apply(key), "config loader returned null");
            return new CacheEntry(Map.copyOf(loaded), now);
        });
        return entry.values();
    }

    /**
     * Evicts local entries. {@code tenantId=0} means a global change and clears
     * every tenant because global values participate in every effective map.
     */
    public void invalidate(long tenantId) {
        if (tenantId < 0) {
            throw new IllegalArgumentException("tenantId must be zero or positive");
        }
        if (tenantId == 0) {
            entries.clear();
        } else {
            entries.remove(tenantId);
        }
    }

    /**
     * Applies a committed configuration change locally and notifies other
     * instances. A failed broadcast is logged and leaves the TTL as fallback;
     * it must not turn a committed write into an apparent failure.
     */
    public void invalidateAndBroadcast(long tenantId) {
        invalidate(tenantId);
        publishInvalidation(tenantId);
    }

    public boolean publishInvalidation(long tenantId) {
        if (tenantId < 0) {
            throw new IllegalArgumentException("tenantId must be zero or positive");
        }
        if (redis == null) {
            return false;
        }
        try {
            redis.convertAndSend(
                    INVALIDATION_CHANNEL,
                    JSON.writeValueAsString(new ConfigInvalidation(tenantId)));
            return true;
        } catch (RuntimeException ex) {
            log.warn("Failed to publish config invalidation (tenantId={}): {}",
                    tenantId, LogSanitizer.sanitize(ex.getMessage()));
            return false;
        }
    }

    private void onMessage(Message message, byte[] pattern) {
        try {
            ConfigInvalidation invalidation = JSON.readValue(
                    new String(message.getBody(), StandardCharsets.UTF_8), ConfigInvalidation.class);
            if (invalidation.tenantId() < 0) {
                log.warn("Ignoring config invalidation with negative tenantId");
                return;
            }
            invalidate(invalidation.tenantId());
        } catch (RuntimeException ex) {
            log.warn("Ignoring malformed config invalidation message: {}", LogSanitizer.sanitize(ex.getMessage()));
        }
    }

    public record ConfigInvalidation(long tenantId) {
    }

    private record CacheEntry(Map<String, String> values, long loadedAtMillis) {
        boolean isExpired(long nowMillis, Duration ttl) {
            return nowMillis - loadedAtMillis >= ttl.toMillis();
        }
    }
}
