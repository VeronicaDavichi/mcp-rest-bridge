package com.veronicadavichi.mcprestbridge.auth;

import com.veronicadavichi.mcprestbridge.common.LogSanitizer;
import com.veronicadavichi.mcprestbridge.config.JacksonConfig;
import com.veronicadavichi.mcprestbridge.infra.context.TenantContext;
import com.veronicadavichi.mcprestbridge.modules.tenant.entity.TenantEntity;
import com.veronicadavichi.mcprestbridge.modules.tenant.mapper.TenantMapper;
import com.veronicadavichi.mcprestbridge.modules.user.entity.UserEntity;
import com.veronicadavichi.mcprestbridge.modules.user.mapper.UserMapper;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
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
 * 60-second user/tenant status cache (U7). Every JWT request re-validates the
 * actor through this cache; mutations evict locally and broadcast on Redis.
 */
@Component
public class UserStatusCache implements InitializingBean, DisposableBean {

    public static final String INVALIDATION_CHANNEL = "mcp:auth:invalidate";
    public static final Duration DEFAULT_TTL = Duration.ofSeconds(60);
    private static final Logger log = LoggerFactory.getLogger(UserStatusCache.class);
    private static final JsonMapper JSON = JacksonConfig.mapperForTests();
    private static final long LISTEN_WAIT_NANOS = Duration.ofSeconds(5).toNanos();

    public record UserStatus(
            long userId,
            long tenantId,
            String username,
            String displayName,
            String role,
            String status,
            String authSource,
            boolean mustChangePassword,
            String tenantCode,
            String tenantStatus,
            Instant tenantExpiresAt) {

        public boolean isUsable(Instant now) {
            if (!"ACTIVE".equals(status) || !"ACTIVE".equals(tenantStatus)) {
                return false;
            }
            return tenantExpiresAt == null || tenantExpiresAt.isAfter(now);
        }
    }

    private final Clock clock;
    private final StringRedisTemplate redis;
    private final UserMapper userMapper;
    private final TenantMapper tenantMapper;
    private final Duration ttl;
    private final ConcurrentHashMap<Long, CacheEntry> entries = new ConcurrentHashMap<>();
    private RedisMessageListenerContainer listenerContainer;

    @Autowired
    public UserStatusCache(
            Clock clock, StringRedisTemplate redis, UserMapper userMapper, TenantMapper tenantMapper) {
        this(clock, redis, userMapper, tenantMapper, DEFAULT_TTL);
    }

    public UserStatusCache(
            Clock clock,
            StringRedisTemplate redis,
            UserMapper userMapper,
            TenantMapper tenantMapper,
            Duration ttl) {
        this.clock = Objects.requireNonNull(clock, "clock");
        this.redis = redis;
        this.userMapper = userMapper;
        this.tenantMapper = tenantMapper;
        if (ttl == null || ttl.isZero() || ttl.isNegative()) {
            throw new IllegalArgumentException("UserStatusCache TTL must be positive");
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
        container.setBeanName("mcp-auth-cache-listener");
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
            log.warn("Auth invalidation listener is not yet subscribed; the 60s TTL remains as fallback");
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
            log.warn("Failed to stop auth invalidation listener: {}", LogSanitizer.sanitize(ex.getMessage()));
        } finally {
            listenerContainer = null;
        }
    }

    /** Returns null when the user is missing or soft-deleted. */
    public UserStatus get(long userId) {
        long now = clock.millis();
        CacheEntry entry = entries.compute(userId, (key, current) -> {
            if (current != null && !current.isExpired(now, ttl)) {
                return current;
            }
            return new CacheEntry(load(key), now);
        });
        return entry.status();
    }

    private UserStatus load(long userId) {
        return TenantContext.callUnscoped(() -> {
            UserEntity user = userMapper.selectById(userId);
            if (user == null || user.getTenantId() == null) {
                return null;
            }
            TenantEntity tenant = tenantMapper.selectById(user.getTenantId());
            if (tenant == null) {
                return null;
            }
            return new UserStatus(
                    user.getId(),
                    user.getTenantId(),
                    user.getUsername(),
                    user.getDisplayName(),
                    user.getRole(),
                    user.getStatus(),
                    user.getAuthSource(),
                    Boolean.TRUE.equals(user.getMustChangePassword()),
                    tenant.getCode(),
                    tenant.getStatus(),
                    tenant.getExpiresAt());
        });
    }

    public void invalidate(long userId) {
        entries.remove(userId);
    }

    public void invalidateTenant(long tenantId) {
        entries.entrySet().removeIf(entry -> {
            UserStatus status = entry.getValue().status();
            return status == null || status.tenantId() == tenantId;
        });
    }

    public void invalidateAndBroadcast(long userId, long tenantId) {
        invalidate(userId);
        if (tenantId > 0) {
            invalidateTenant(tenantId);
        }
        publish(new AuthInvalidation(userId, tenantId > 0 ? tenantId : null));
    }

    public void invalidateTenantAndBroadcast(long tenantId) {
        invalidateTenant(tenantId);
        publish(new AuthInvalidation(null, tenantId));
    }

    public boolean publish(AuthInvalidation invalidation) {
        if (redis == null) {
            return false;
        }
        try {
            redis.convertAndSend(INVALIDATION_CHANNEL, JSON.writeValueAsString(invalidation));
            return true;
        } catch (RuntimeException ex) {
            log.warn("Failed to publish auth invalidation (userId={}, tenantId={}): {}",
                    invalidation.userId(), invalidation.tenantId(),
                    LogSanitizer.sanitize(ex.getMessage()));
            return false;
        }
    }

    private void onMessage(Message message, byte[] pattern) {
        try {
            AuthInvalidation invalidation = JSON.readValue(
                    new String(message.getBody(), StandardCharsets.UTF_8), AuthInvalidation.class);
            if (invalidation.userId() != null) {
                invalidate(invalidation.userId());
            }
            if (invalidation.tenantId() != null) {
                invalidateTenant(invalidation.tenantId());
            }
        } catch (RuntimeException ex) {
            log.warn("Ignoring malformed auth invalidation message: {}", LogSanitizer.sanitize(ex.getMessage()));
        }
    }

    public record AuthInvalidation(Long userId, Long tenantId) {
    }

    private record CacheEntry(UserStatus status, long loadedAtMillis) {
        boolean isExpired(long nowMillis, Duration ttl) {
            return nowMillis - loadedAtMillis >= ttl.toMillis();
        }
    }
}
