package com.veronicadavichi.mcprestbridge.auth;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.veronicadavichi.mcprestbridge.common.BizException;
import com.veronicadavichi.mcprestbridge.common.ErrorCode;
import com.veronicadavichi.mcprestbridge.infra.context.TenantContext;
import com.veronicadavichi.mcprestbridge.modules.access.entity.ClientTokenEntity;
import com.veronicadavichi.mcprestbridge.modules.access.mapper.ClientTokenMapper;
import com.veronicadavichi.mcprestbridge.modules.tenant.entity.TenantEntity;
import com.veronicadavichi.mcprestbridge.modules.tenant.mapper.TenantMapper;
import com.veronicadavichi.mcprestbridge.modules.user.entity.UserEntity;
import com.veronicadavichi.mcprestbridge.modules.user.mapper.UserMapper;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Service;

/**
 * api-key validation for MCP transports (T-U9). Tokens are looked up live by
 * prefix-derived tenant + SHA-256 hash, so disable/delete take effect at once;
 * user and tenant state are also checked against the database.
 */
@Service
public class ApiKeyAuthenticator {

    private final ClientTokenMapper tokenMapper;
    private final UserMapper userMapper;
    private final TenantMapper tenantMapper;
    private final Clock clock;
    private final ThreadPoolTaskExecutor mcpAsync;

    public ApiKeyAuthenticator(
            ClientTokenMapper tokenMapper,
            UserMapper userMapper,
            TenantMapper tenantMapper,
            Clock clock,
            @Qualifier("mcpAsync") ThreadPoolTaskExecutor mcpAsync) {
        this.tokenMapper = tokenMapper;
        this.userMapper = userMapper;
        this.tenantMapper = tenantMapper;
        this.clock = clock;
        this.mcpAsync = mcpAsync;
    }

    public AuthContext.Principal authenticate(String rawToken, String clientIp) {
        Long tenantId = TokenCodec.tenantIdOf(rawToken);
        if (tenantId == null) {
            throw unauthorized();
        }
        String hash = TokenCodec.sha256Hex(rawToken);
        Instant now = clock.instant();
        ClientTokenEntity token = TenantContext.callUnscoped(() -> tokenMapper.selectOne(
                new QueryWrapper<ClientTokenEntity>()
                        .eq("tenant_id", tenantId)
                        .eq("token_hash", hash)
                        .eq("token_type", "CLIENT")));
        if (token == null || !"ACTIVE".equals(token.getStatus())) {
            throw unauthorized();
        }
        if (token.getExpiresAt() != null && !token.getExpiresAt().isAfter(now)) {
            throw unauthorized();
        }
        UserEntity user = TenantContext.callUnscoped(() -> userMapper.selectById(token.getUserId()));
        if (user == null || !"ACTIVE".equals(user.getStatus())
                || !tenantId.equals(user.getTenantId())) {
            throw unauthorized();
        }
        TenantEntity tenant = tenantMapper.selectById(tenantId);
        if (tenant == null || !"ACTIVE".equals(tenant.getStatus())
                || (tenant.getExpiresAt() != null && !tenant.getExpiresAt().isAfter(now))) {
            throw unauthorized();
        }
        recordUsage(token.getId(), tenantId, now, clientIp);
        return new AuthContext.Principal(
                user.getId(),
                user.getUsername(),
                user.getDisplayName(),
                user.getRole(),
                tenantId,
                tenant.getCode(),
                "MCP",
                token.getId(),
                token.getScopeMode(),
                false);
    }

    private void recordUsage(long tokenId, long tenantId, Instant now, String clientIp) {
        String ip = clientIp == null || clientIp.isBlank() ? null : clientIp;
        Timestamp timestamp = Timestamp.from(now);
        mcpAsync.execute(() -> TenantContext.runAs(tenantId, () -> {
            try {
                tokenMapper.updateLastUsed(tokenId, tenantId, timestamp, ip);
            } catch (RuntimeException ignored) {
                // Usage statistics must never break authentication.
            }
        }));
    }

    private static BizException unauthorized() {
        return new BizException(ErrorCode.UNAUTHORIZED, "未认证");
    }
}
