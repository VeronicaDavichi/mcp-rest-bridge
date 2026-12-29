package com.veronicadavichi.mcprestbridge.mcp.runtime;

import com.veronicadavichi.mcprestbridge.common.LogSanitizer;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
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
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.json.JsonMapper;

/**
 * Per-tenant MCP bundle cache (007 RT2). A cache miss rebuilds the bundle via
 * {@link McpToolCatalogService}; service/tool/auth-parameter/config writes call
 * {@link #invalidateAfterCommit(long)} so the next request (initialize,
 * {@code GET /sse}, form-2/3 request) sees the committed change. Form-1 sessions
 * keep their own snapshot and are deliberately unaffected.
 *
 * <p>Invalidation is local plus a Redis pub/sub message on
 * {@value #INVALIDATION_CHANNEL}; a 60s TTL is the safety net if a broadcast is
 * lost. {@code tenantId=0} is a global change and clears every tenant (the
 * {@code mcp.file_interface_enabled} GLOBAL switch uses this path).</p>
 */
@Component
public class McpBundleManager implements InitializingBean, DisposableBean {

    public static final String INVALIDATION_CHANNEL = "mcp:bundle:invalidate";
    public static final Duration DEFAULT_TTL = Duration.ofSeconds(60);

    private static final Logger log = LoggerFactory.getLogger(McpBundleManager.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final long LISTEN_WAIT_NANOS = Duration.ofSeconds(5).toNanos();

    private final LongFunction<TenantMcpBundle> loader;
    private final Clock clock;
    private final StringRedisTemplate redis;
    private final Duration ttl;
    private final ConcurrentHashMap<Long, CacheEntry> entries = new ConcurrentHashMap<>();
    private RedisMessageListenerContainer listenerContainer;

    @Autowired
    public McpBundleManager(McpToolCatalogService catalogService, Clock clock, StringRedisTemplate redis) {
        this(catalogService::load, clock, redis, DEFAULT_TTL);
    }

    McpBundleManager(
            LongFunction<TenantMcpBundle> loader,
            Clock clock,
            StringRedisTemplate redis,
            Duration ttl) {
        this.loader = Objects.requireNonNull(loader, "loader");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.redis = redis;
        if (ttl == null || ttl.isZero() || ttl.isNegative()) {
            throw new IllegalArgumentException("McpBundleManager TTL must be positive");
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
        container.setBeanName("mcp-bundle-cache-listener");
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
            log.warn("MCP bundle invalidation listener is not yet subscribed; the 60s TTL remains as fallback");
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
            log.warn("Failed to stop MCP bundle invalidation listener: {}", LogSanitizer.sanitize(ex.getMessage()));
        } finally {
            listenerContainer = null;
        }
    }

    /** Returns the cached bundle for a tenant, rebuilding it on a miss or after the TTL. */
    public TenantMcpBundle get(long tenantId) {
        if (tenantId <= 0) {
            throw new IllegalArgumentException("tenantId must be positive");
        }
        long now = clock.millis();
        CacheEntry entry = entries.compute(tenantId, (key, current) -> {
            if (current != null && !current.isExpired(now, ttl)) {
                return current;
            }
            TenantMcpBundle loaded = Objects.requireNonNull(
                    loader.apply(key), "bundle loader returned null");
            return new CacheEntry(loaded, now);
        });
        return entry.bundle();
    }

    /** Evicts local entries; {@code tenantId=0} clears every tenant (global change). */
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
     * Evicts locally and notifies other instances. A failed broadcast is logged
     * and leaves the TTL as fallback; it never fails the already-committed write.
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
                    JSON.writeValueAsString(new BundleInvalidation(tenantId)));
            return true;
        } catch (RuntimeException ex) {
            log.warn("Failed to publish MCP bundle invalidation (tenantId={}): {}",
                    tenantId, LogSanitizer.sanitize(ex.getMessage()));
            return false;
        }
    }

    /**
     * Runs invalidation after the surrounding transaction commits, or
     * immediately when there is no transaction.
     */
    public void invalidateAfterCommit(long tenantId) {
        if (tenantId < 0) {
            throw new IllegalArgumentException("tenantId must be zero or positive");
        }
        if (TransactionSynchronizationManager.isSynchronizationActive()
                && TransactionSynchronizationManager.isActualTransactionActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    invalidateAndBroadcast(tenantId);
                }
            });
        } else {
            invalidateAndBroadcast(tenantId);
        }
    }

    private void onMessage(Message message, byte[] pattern) {
        try {
            BundleInvalidation invalidation = JSON.readValue(
                    new String(message.getBody(), StandardCharsets.UTF_8), BundleInvalidation.class);
            if (invalidation.tenantId() < 0) {
                log.warn("Ignoring MCP bundle invalidation with negative tenantId");
                return;
            }
            invalidate(invalidation.tenantId());
        } catch (RuntimeException ex) {
            log.warn("Ignoring malformed MCP bundle invalidation message: {}",
                    LogSanitizer.sanitize(ex.getMessage()));
        }
    }

    public record BundleInvalidation(long tenantId) {
    }

    private record CacheEntry(TenantMcpBundle bundle, long loadedAtMillis) {
        boolean isExpired(long nowMillis, Duration ttl) {
            return nowMillis - loadedAtMillis >= ttl.toMillis();
        }
    }
}
