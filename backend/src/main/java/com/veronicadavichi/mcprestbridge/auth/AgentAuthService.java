package com.veronicadavichi.mcprestbridge.auth;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.veronicadavichi.mcprestbridge.auth.AuthContext.Principal;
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
 * Admin-MCP credential check: only {@code agt_} tokens with token_type=AGENT.
 * Every request hits the database (no cache), so disable/delete is immediate.
 */
@Service
public class AgentAuthService {

    private final ClientTokenMapper tokenMapper;
    private final UserMapper userMapper;
    private final TenantMapper tenantMapper;
    private final ThreadPoolTaskExecutor mcpAsync;
    private final Clock clock;

    public AgentAuthService(
            ClientTokenMapper tokenMapper,
            UserMapper userMapper,
            TenantMapper tenantMapper,
            @Qualifier("mcpAsync") ThreadPoolTaskExecutor mcpAsync,
            Clock clock) {
        this.tokenMapper = tokenMapper;
        this.userMapper = userMapper;
        this.tenantMapper = tenantMapper;
        this.mcpAsync = mcpAsync;
        this.clock = clock;
    }

    public Principal authenticate(String rawToken, String clientIp) {
        if (!TokenCodec.isAgentToken(rawToken)) {
            throw unauthorized();
        }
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
                        .eq("token_type", "AGENT")));
        if (token == null || !"AGENT".equals(token.getTokenType()) || !"ACTIVE".equals(token.getStatus())) {
            throw unauthorized();
        }
        if (token.getExpiresAt() == null || !token.getExpiresAt().isAfter(now)) {
            throw unauthorized();
        }
        UserEntity user = TenantContext.callUnscoped(() -> userMapper.selectById(token.getUserId()));
        if (user == null || !"ACTIVE".equals(user.getStatus()) || !tenantId.equals(user.getTenantId())) {
            throw unauthorized();
        }
        TenantEntity tenant = tenantMapper.selectById(tenantId);
        if (tenant == null || !"ACTIVE".equals(tenant.getStatus())
                || (tenant.getExpiresAt() != null && !tenant.getExpiresAt().isAfter(now))) {
            throw unauthorized();
        }
        recordUsage(token.getId(), tenantId, now, clientIp);
        return new Principal(
                user.getId(),
                user.getUsername(),
                user.getDisplayName(),
                user.getRole(),
                tenantId,
                tenant.getCode(),
                "AGENT",
                token.getId(),
                "ALL",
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
