package com.veronicadavichi.mcprestbridge.modules.access.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.veronicadavichi.mcprestbridge.auth.AuthContext.Principal;
import com.veronicadavichi.mcprestbridge.auth.PermissionService;
import com.veronicadavichi.mcprestbridge.auth.TokenCodec;
import com.veronicadavichi.mcprestbridge.common.BizException;
import com.veronicadavichi.mcprestbridge.common.ErrorCode;
import com.veronicadavichi.mcprestbridge.common.PageParams;
import com.veronicadavichi.mcprestbridge.common.PageResult;
import com.veronicadavichi.mcprestbridge.common.TraceIdFilter;
import com.veronicadavichi.mcprestbridge.common.ValidationError;
import com.veronicadavichi.mcprestbridge.common.ValidationErrors;
import com.veronicadavichi.mcprestbridge.infra.dto.AuditEvent;
import com.veronicadavichi.mcprestbridge.infra.service.AuditService;
import com.veronicadavichi.mcprestbridge.infra.service.SnowflakeIdGenerator;
import com.veronicadavichi.mcprestbridge.infra.context.TenantContext;
import com.veronicadavichi.mcprestbridge.modules.access.dto.AgentTokenCreateRequest;
import com.veronicadavichi.mcprestbridge.modules.access.dto.AgentTokenCreatedResponse;
import com.veronicadavichi.mcprestbridge.modules.access.dto.AgentTokenStatusResult;
import com.veronicadavichi.mcprestbridge.modules.access.dto.AgentTokenView;
import com.veronicadavichi.mcprestbridge.modules.access.entity.ClientTokenEntity;
import com.veronicadavichi.mcprestbridge.modules.access.mapper.ClientTokenMapper;
import com.veronicadavichi.mcprestbridge.modules.user.entity.UserEntity;
import com.veronicadavichi.mcprestbridge.modules.user.mapper.UserMapper;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Admin-MCP agent tokens (011 G1~G6): reuses mcp_client_token with
 * token_type='AGENT', separate from data-plane api-keys. Plaintext is returned
 * once; only SHA-256 + prefix are stored. Validation happens on every admin-MCP
 * request (no cache) so disable/delete takes effect immediately.
 */
@Service
public class AgentTokenService {

    private static final Set<String> STATUSES = Set.of("ACTIVE", "DISABLED");
    private static final Duration DEFAULT_TTL = Duration.ofDays(90);
    private static final String AGENT = "AGENT";

    private final ClientTokenMapper tokenMapper;
    private final UserMapper userMapper;
    private final PermissionService permissionService;
    private final SnowflakeIdGenerator idGenerator;
    private final AuditService auditService;
    private final Clock clock;

    public AgentTokenService(
            ClientTokenMapper tokenMapper,
            UserMapper userMapper,
            PermissionService permissionService,
            SnowflakeIdGenerator idGenerator,
            AuditService auditService,
            Clock clock) {
        this.tokenMapper = tokenMapper;
        this.userMapper = userMapper;
        this.permissionService = permissionService;
        this.idGenerator = idGenerator;
        this.auditService = auditService;
        this.clock = clock;
    }

    public PageResult<AgentTokenView> list(PageParams params, Principal actor) {
        requireManage(actor);
        QueryWrapper<ClientTokenEntity> query = new QueryWrapper<>();
        query.eq("token_type", AGENT).orderByDesc("created_at", "id");
        Page<ClientTokenEntity> page = new Page<>(params.page(), params.pageSize());
        tokenMapper.selectPage(page, query);
        return PageResult.of(toViews(page.getRecords()), page.getTotal(), params);
    }

    @Transactional
    public AgentTokenCreatedResponse create(AgentTokenCreateRequest request, Principal actor) {
        requireManage(actor);
        if (request == null) {
            throw validationErrors(List.of(new ValidationError("body", "请求体不能为空")));
        }
        Instant now = clock.instant();
        List<ValidationError> errors = new ArrayList<>();
        String name = trim(request.name());
        if (name == null || name.length() > 100) {
            errors.add(new ValidationError("name", "name 长度必须为 1..100"));
        }
        String description = trim(request.description());
        if (description != null && description.length() > 500) {
            errors.add(new ValidationError("description", "description 不能超过 500 字符"));
        }
        if (Boolean.TRUE.equals(request.neverExpires())) {
            errors.add(new ValidationError("neverExpires", "agent token 不支持永久有效"));
        }
        Instant expiresAt;
        if (request.expiresAt() == null) {
            expiresAt = now.plus(DEFAULT_TTL);
        } else {
            if (!request.expiresAt().isAfter(now)) {
                errors.add(new ValidationError("expiresAt", "过期时间必须晚于当前时间"));
            }
            expiresAt = request.expiresAt();
        }
        if (!errors.isEmpty()) {
            throw validationErrors(errors);
        }
        TokenCodec.GeneratedToken generated = TokenCodec.generateAgent(actor.tenantId());
        ClientTokenEntity token = new ClientTokenEntity();
        token.setId(idGenerator.nextId());
        token.setTenantId(actor.tenantId());
        token.setUserId(actor.userId());
        token.setName(name);
        token.setTokenPrefix(generated.prefix());
        token.setTokenHash(generated.hash());
        token.setStatus("ACTIVE");
        token.setScopeMode("ALL");
        token.setTokenType(AGENT);
        token.setExpiresAt(expiresAt);
        token.setDescription(description);
        token.setCreatedAt(now);
        token.setCreatedBy(actor.userId());
        token.setUpdatedAt(now);
        token.setUpdatedBy(actor.userId());
        token.setVersion(0);
        token.setDeletedSeq(0L);
        TenantContext.callUnscoped(() -> tokenMapper.insert(token));
        audit(actor, "AGENT_TOKEN_CREATE", token.getId(), name, Map.of("id", token.getId(), "name", name));
        AgentTokenView view = toViews(List.of(token)).get(0);
        return new AgentTokenCreatedResponse(generated.plaintext(), view);
    }

    @Transactional
    public AgentTokenStatusResult setStatus(long id, String rawStatus, Principal actor) {
        requireManage(actor);
        String status = rawStatus == null ? null : rawStatus.trim().toUpperCase(java.util.Locale.ROOT);
        if (status == null || !STATUSES.contains(status)) {
            throw validationErrors(List.of(new ValidationError(
                    "status", "status 必须为 ACTIVE 或 DISABLED")));
        }
        ClientTokenEntity token = requireAgentToken(id);
        if (status.equals(token.getStatus())) {
            return new AgentTokenStatusResult(id, status);
        }
        Instant now = clock.instant();
        token.setStatus(status);
        token.setUpdatedAt(now);
        token.setUpdatedBy(actor.userId());
        if (tokenMapper.updateById(token) == 0) {
            throw new BizException(ErrorCode.NOT_FOUND, "agent token 不存在");
        }
        audit(actor, "AGENT_TOKEN_STATUS", id, token.getName(),
                Map.of("id", id, "name", token.getName(), "status", status));
        return new AgentTokenStatusResult(id, status);
    }

    @Transactional
    public void delete(long id, Principal actor) {
        requireManage(actor);
        ClientTokenEntity token = requireAgentToken(id);
        Instant now = clock.instant();
        int rows = tokenMapper.softDelete(id, actor.tenantId(), Timestamp.from(now), actor.userId());
        if (rows == 0) {
            throw new BizException(ErrorCode.NOT_FOUND, "agent token 不存在");
        }
        audit(actor, "AGENT_TOKEN_DELETE", id, token.getName(),
                Map.of("id", id, "name", token.getName()));
    }

    private void requireManage(Principal actor) {
        permissionService.require(actor, PermissionService.Action.AGENT_TOKEN_MANAGE,
                new PermissionService.Target(actor.tenantId()));
    }

    private ClientTokenEntity requireAgentToken(long id) {
        ClientTokenEntity token = tokenMapper.selectById(id);
        if (token == null || !AGENT.equals(token.getTokenType())) {
            throw new BizException(ErrorCode.NOT_FOUND, "agent token 不存在");
        }
        return token;
    }

    private List<AgentTokenView> toViews(List<ClientTokenEntity> tokens) {
        if (tokens.isEmpty()) {
            return List.of();
        }
        Set<Long> ownerIds = new LinkedHashSet<>();
        for (ClientTokenEntity token : tokens) {
            ownerIds.add(token.getUserId());
        }
        Map<Long, String> ownerNames = new LinkedHashMap<>();
        for (UserEntity user : userMapper.selectBatchIds(ownerIds)) {
            ownerNames.put(user.getId(), user.getDisplayName() == null || user.getDisplayName().isBlank()
                    ? user.getUsername() : user.getDisplayName());
        }
        List<AgentTokenView> views = new ArrayList<>();
        for (ClientTokenEntity token : tokens) {
            views.add(new AgentTokenView(
                    token.getId(), token.getName(), token.getTokenPrefix(), token.getStatus(),
                    token.getExpiresAt(), token.getLastUsedAt(), token.getLastUsedIp(),
                    token.getUserId(), ownerNames.get(token.getUserId()),
                    token.getCreatedAt(), token.getUpdatedAt()));
        }
        return views;
    }

    private void audit(
            Principal actor, String action, Long targetId, String targetName, Map<String, Object> detail) {
        auditService.record(AuditEvent.builder(actor.tenantId(), "CONSOLE", action)
                .userId(actor.userId())
                .userName(actor.username())
                .targetType("AGENT_TOKEN")
                .targetId(targetId)
                .targetName(targetName)
                .requestId(TraceIdFilter.currentOrCreate())
                .detail(detail)
                .build());
    }

    private static BizException validationErrors(List<ValidationError> errors) {
        return new BizException(ErrorCode.VALIDATION_ERROR, ErrorCode.VALIDATION_ERROR.defaultMessage(),
                ValidationErrors.data(errors));
    }

    private static String trim(String raw) {
        if (raw == null) {
            return null;
        }
        String value = raw.trim();
        return value.isEmpty() ? null : value;
    }
}
