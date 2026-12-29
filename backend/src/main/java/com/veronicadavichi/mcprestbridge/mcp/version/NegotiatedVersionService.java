package com.veronicadavichi.mcprestbridge.mcp.version;

import com.veronicadavichi.mcprestbridge.config.StartupGuard;
import com.veronicadavichi.mcprestbridge.infra.context.TenantContext;
import com.veronicadavichi.mcprestbridge.mcp.protocol.McpProtocol;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

/**
 * Token-scoped "last negotiated version" cache (M15): Redis primary with the
 * mcp_negotiated_version table as fallback. It is purely compatibility state
 * and never participates in authentication.
 */
@Service
public class NegotiatedVersionService {

    public static final String KEY_PREFIX = "mcp:negotiated:";
    private static final Logger log = LoggerFactory.getLogger(NegotiatedVersionService.class);

    private final StringRedisTemplate redis;
    private final NegotiatedVersionMapper mapper;
    private final Duration ttl;
    private final Clock clock;

    public NegotiatedVersionService(
            StartupGuard startupGuard,
            StringRedisTemplate redis,
            NegotiatedVersionMapper mapper,
            Clock clock) {
        this.redis = redis;
        this.mapper = mapper;
        this.ttl = startupGuard.properties().negotiatedVersionTtl();
        this.clock = clock;
    }

    /** Returns the cached version when the token has a fresh entry, otherwise null. */
    public String get(long tokenId, long tenantId) {
        try {
            if (redis != null) {
                String cached = redis.opsForValue().get(KEY_PREFIX + tokenId);
                if (cached != null && (McpProtocol.supportedForm2(cached)
                        || McpProtocol.FORM3_VERSION.equals(cached))) {
                    return cached;
                }
            }
        } catch (RuntimeException ex) {
            log.warn("Negotiated version Redis read failed; falling back to DB: {}",
                    ex.getClass().getSimpleName());
        }
        return loadFromDb(tokenId, tenantId);
    }

    public void put(long tokenId, long tenantId, String version) {
        Instant now = clock.instant();
        Instant expiresAt = now.plus(ttl);
        TenantContext.callUnscoped(() -> {
            NegotiatedVersionEntity existing = mapper.selectById(tokenId);
            if (existing == null) {
                NegotiatedVersionEntity entity = new NegotiatedVersionEntity();
                entity.setTokenId(tokenId);
                entity.setTenantId(tenantId);
                entity.setProtocolVersion(version);
                entity.setUpdatedAt(now);
                entity.setExpiresAt(expiresAt);
                try {
                    mapper.insert(entity);
                } catch (DuplicateKeyException race) {
                    update(tokenId, version, now, expiresAt);
                }
            } else {
                update(tokenId, version, now, expiresAt);
            }
            return null;
        });
        try {
            if (redis != null) {
                redis.opsForValue().set(KEY_PREFIX + tokenId, version, ttl);
            }
        } catch (RuntimeException ex) {
            log.warn("Negotiated version Redis write failed; DB row remains authoritative: {}",
                    ex.getClass().getSimpleName());
        }
    }

    private void update(long tokenId, String version, Instant now, Instant expiresAt) {
        NegotiatedVersionEntity entity = new NegotiatedVersionEntity();
        entity.setTokenId(tokenId);
        entity.setProtocolVersion(version);
        entity.setUpdatedAt(now);
        entity.setExpiresAt(expiresAt);
        mapper.updateById(entity);
    }

    private String loadFromDb(long tokenId, long tenantId) {
        return TenantContext.callUnscoped(() -> {
            NegotiatedVersionEntity entity = mapper.selectById(tokenId);
            if (entity == null || entity.getTenantId() == null || entity.getTenantId() != tenantId) {
                return null;
            }
            if (entity.getExpiresAt() != null && !entity.getExpiresAt().isAfter(clock.instant())) {
                mapper.deleteById(tokenId);
                return null;
            }
            return entity.getProtocolVersion();
        });
    }
}
