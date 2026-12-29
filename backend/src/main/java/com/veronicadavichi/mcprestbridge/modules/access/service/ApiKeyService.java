package com.veronicadavichi.mcprestbridge.modules.access.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.veronicadavichi.mcprestbridge.auth.AuthContext.Principal;
import com.veronicadavichi.mcprestbridge.auth.PermissionService;
import com.veronicadavichi.mcprestbridge.auth.PermissionService.Action;
import com.veronicadavichi.mcprestbridge.auth.PermissionService.Target;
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
import com.veronicadavichi.mcprestbridge.modules.access.dto.ApiKeyCreateRequest;
import com.veronicadavichi.mcprestbridge.modules.access.dto.ApiKeyCreatedResponse;
import com.veronicadavichi.mcprestbridge.modules.access.dto.ApiKeyScopeRequest;
import com.veronicadavichi.mcprestbridge.modules.access.dto.ApiKeyScopeView;
import com.veronicadavichi.mcprestbridge.modules.access.dto.ApiKeyStatusResult;
import com.veronicadavichi.mcprestbridge.modules.access.dto.ApiKeyView;
import com.veronicadavichi.mcprestbridge.modules.access.entity.ClientTokenEntity;
import com.veronicadavichi.mcprestbridge.modules.access.mapper.ClientTokenMapper;
import com.veronicadavichi.mcprestbridge.modules.access.mapper.TokenServiceScopeMapper;
import com.veronicadavichi.mcprestbridge.modules.service.entity.ServiceEntity;
import com.veronicadavichi.mcprestbridge.modules.service.mapper.ServiceMapper;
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
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ApiKeyService {

    private static final Set<String> STATUSES = Set.of("ACTIVE", "DISABLED");
    private static final Set<String> SCOPE_MODES = Set.of("ALL", "WHITELIST");
    private static final Set<String> LIST_SCOPES = Set.of("mine", "tenant");
    private static final Duration DEFAULT_TTL = Duration.ofDays(90);

    private final ClientTokenMapper tokenMapper;
    private final TokenServiceScopeMapper scopeMapper;
    private final UserMapper userMapper;
    private final ServiceMapper serviceMapper;
    private final PermissionService permissionService;
    private final SnowflakeIdGenerator idGenerator;
    private final AuditService auditService;
    private final Clock clock;

    public ApiKeyService(
            ClientTokenMapper tokenMapper,
            TokenServiceScopeMapper scopeMapper,
            UserMapper userMapper,
            ServiceMapper serviceMapper,
            PermissionService permissionService,
            SnowflakeIdGenerator idGenerator,
            AuditService auditService,
            Clock clock) {
        this.tokenMapper = tokenMapper;
        this.scopeMapper = scopeMapper;
        this.userMapper = userMapper;
        this.serviceMapper = serviceMapper;
        this.permissionService = permissionService;
        this.idGenerator = idGenerator;
        this.auditService = auditService;
        this.clock = clock;
    }

    public PageResult<ApiKeyView> list(
            String rawScope, String rawStatus, PageParams params, Principal actor) {
        List<ValidationError> errors = new ArrayList<>();
        String scope = rawScope == null || rawScope.isBlank()
                ? "mine" : rawScope.trim().toLowerCase(Locale.ROOT);
        if (!LIST_SCOPES.contains(scope)) {
            errors.add(new ValidationError("scope", "scope 必须为 mine 或 tenant"));
        }
        String status = null;
        if (rawStatus != null && !rawStatus.isBlank()) {
            status = rawStatus.trim().toUpperCase(Locale.ROOT);
            if (!STATUSES.contains(status)) {
                errors.add(new ValidationError("status", "status 必须为 ACTIVE 或 DISABLED"));
            }
        }
        if (!errors.isEmpty()) {
            throw validationErrors(errors);
        }
        if ("tenant".equals(scope)) {
            permissionService.require(actor, Action.APIKEY_TENANT_READ, new Target(actor.tenantId()));
        }
        QueryWrapper<ClientTokenEntity> query = new QueryWrapper<>();
        query.eq("token_type", "CLIENT");
        if ("mine".equals(scope)) {
            query.eq("user_id", actor.userId());
        }
        if (status != null) {
            query.eq("status", status);
        }
        query.orderByDesc("created_at", "id");
        Page<ClientTokenEntity> page = new Page<>(params.page(), params.pageSize());
        tokenMapper.selectPage(page, query);
        List<ApiKeyView> items = toViews(page.getRecords());
        return PageResult.of(items, page.getTotal(), params);
    }

    @Transactional
    public ApiKeyCreatedResponse create(ApiKeyCreateRequest request, Principal actor) {
        if (request == null) {
            throw validationErrors(List.of(new ValidationError("body", "请求体不能为空")));
        }
        Instant now = clock.instant();
        List<ValidationError> errors = new ArrayList<>();
        String name = trim(request.getName());
        if (name == null || name.length() > 100) {
            errors.add(new ValidationError("name", "name 长度必须为 1..100"));
        }
        String description = trim(request.getDescription());
        if (description != null && description.length() > 500) {
            errors.add(new ValidationError("description", "description 不能超过 500 字符"));
        }
        boolean neverExpires = Boolean.TRUE.equals(request.getNeverExpires());
        Instant expiresAt;
        if (request.getExpiresAt() != null && neverExpires) {
            errors.add(new ValidationError("neverExpires", "expiresAt 与 neverExpires 不能同时提供"));
            expiresAt = null;
        } else if (neverExpires) {
            expiresAt = null;
        } else if (request.getExpiresAt() != null) {
            if (!request.getExpiresAt().isAfter(now)) {
                errors.add(new ValidationError("expiresAt", "过期时间必须晚于当前时间"));
            }
            expiresAt = request.getExpiresAt();
        } else {
            expiresAt = now.plus(DEFAULT_TTL);
        }
        if (!errors.isEmpty()) {
            throw validationErrors(errors);
        }
        TokenCodec.GeneratedToken generated = TokenCodec.generate(actor.tenantId());
        ClientTokenEntity token = new ClientTokenEntity();
        token.setId(idGenerator.nextId());
        token.setTenantId(actor.tenantId());
        token.setUserId(actor.userId());
        token.setName(name);
        token.setTokenPrefix(generated.prefix());
        token.setTokenHash(generated.hash());
        token.setStatus("ACTIVE");
        token.setScopeMode("ALL");
        token.setTokenType("CLIENT");
        token.setExpiresAt(expiresAt);
        token.setDescription(description);
        token.setCreatedAt(now);
        token.setCreatedBy(actor.userId());
        token.setUpdatedAt(now);
        token.setUpdatedBy(actor.userId());
        token.setVersion(0);
        token.setDeletedSeq(0L);
        TenantContext.callUnscoped(() -> tokenMapper.insert(token));
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("id", token.getId());
        detail.put("name", name);
        detail.put("neverExpires", neverExpires);
        audit(actor, "APIKEY_CREATE", token.getId(), name, detail);
        ApiKeyView view = toViews(List.of(token)).get(0);
        return new ApiKeyCreatedResponse(generated.plaintext(), view);
    }

    @Transactional
    public ApiKeyStatusResult setStatus(long id, String rawStatus, Principal actor) {
        String status = rawStatus == null ? null : rawStatus.trim().toUpperCase(Locale.ROOT);
        if (status == null || !STATUSES.contains(status)) {
            throw validationErrors(List.of(new ValidationError(
                    "status", "status 必须为 ACTIVE 或 DISABLED")));
        }
        ClientTokenEntity token = requireToken(id);
        requireManage(actor, token);
        if (status.equals(token.getStatus())) {
            return new ApiKeyStatusResult(id, status);
        }
        Instant now = clock.instant();
        token.setStatus(status);
        token.setUpdatedAt(now);
        token.setUpdatedBy(actor.userId());
        if (tokenMapper.updateById(token) == 0) {
            throw new BizException(ErrorCode.NOT_FOUND, "api-key 不存在");
        }
        audit(actor, "APIKEY_STATUS", id, token.getName(),
                Map.of("id", id, "name", token.getName(), "status", status));
        return new ApiKeyStatusResult(id, status);
    }

    @Transactional
    public void delete(long id, Principal actor) {
        ClientTokenEntity token = requireToken(id);
        requireManage(actor, token);
        Instant now = clock.instant();
        int rows = tokenMapper.softDelete(id, actor.tenantId(), Timestamp.from(now), actor.userId());
        if (rows == 0) {
            throw new BizException(ErrorCode.NOT_FOUND, "api-key 不存在");
        }
        audit(actor, "APIKEY_DELETE", id, token.getName(),
                Map.of("id", id, "name", token.getName()));
    }

    @Transactional
    public ApiKeyScopeView setServices(long id, ApiKeyScopeRequest request, Principal actor) {
        ClientTokenEntity token = requireToken(id);
        requireManage(actor, token);
        if (request == null) {
            throw validationErrors(List.of(new ValidationError("body", "请求体不能为空")));
        }
        String scopeMode = request.getScopeMode() == null
                ? null : request.getScopeMode().trim().toUpperCase(Locale.ROOT);
        if (scopeMode == null || !SCOPE_MODES.contains(scopeMode)) {
            throw validationErrors(List.of(new ValidationError(
                    "scopeMode", "scopeMode 必须为 ALL 或 WHITELIST")));
        }
        List<ValidationError> errors = new ArrayList<>();
        List<Long> serviceIds = parseServiceIds(request.getServiceIds(), errors);
        if ("ALL".equals(scopeMode) && !serviceIds.isEmpty()) {
            errors.add(new ValidationError("serviceIds", "scopeMode=ALL 时 serviceIds 必须为空"));
        }
        if (!errors.isEmpty()) {
            throw validationErrors(errors);
        }
        if ("WHITELIST".equals(scopeMode) && !serviceIds.isEmpty()) {
            List<ServiceEntity> found = serviceMapper.selectList(new QueryWrapper<ServiceEntity>()
                    .select("id").in("id", serviceIds));
            Set<Long> foundIds = new LinkedHashSet<>();
            for (ServiceEntity service : found) {
                foundIds.add(service.getId());
            }
            if (foundIds.size() != serviceIds.size()) {
                throw new BizException(ErrorCode.FORBIDDEN, "服务不存在或不属于当前租户");
            }
        }
        Instant now = clock.instant();
        token.setScopeMode(scopeMode);
        token.setUpdatedAt(now);
        token.setUpdatedBy(actor.userId());
        if (tokenMapper.updateById(token) == 0) {
            throw new BizException(ErrorCode.NOT_FOUND, "api-key 不存在");
        }
        scopeMapper.deleteByToken(actor.tenantId(), id);
        if ("WHITELIST".equals(scopeMode)) {
            Timestamp ts = Timestamp.from(now);
            for (Long serviceId : serviceIds) {
                scopeMapper.insertRow(actor.tenantId(), id, serviceId, ts);
            }
        }
        audit(actor, "APIKEY_SCOPE", id, token.getName(),
                Map.of("id", id, "name", token.getName(), "scopeMode", scopeMode));
        List<String> ids = serviceIds.stream().map(String::valueOf).toList();
        return new ApiKeyScopeView(scopeMode, ids);
    }

    private void requireManage(Principal actor, ClientTokenEntity token) {
        boolean canManageOthers =
                permissionService.can(actor, Action.APIKEY_MANAGE_OTHER, new Target(actor.tenantId()));
        if (!canManageOthers && (token.getUserId() == null || token.getUserId() != actor.userId())) {
            throw new BizException(ErrorCode.FORBIDDEN, "无权限");
        }
    }

    private ClientTokenEntity requireToken(long id) {
        ClientTokenEntity token = tokenMapper.selectById(id);
        if (token == null || !"CLIENT".equals(token.getTokenType())) {
            throw new BizException(ErrorCode.NOT_FOUND, "api-key 不存在");
        }
        return token;
    }

    private List<ApiKeyView> toViews(List<ClientTokenEntity> tokens) {
        if (tokens.isEmpty()) {
            return List.of();
        }
        Set<Long> userIds = new LinkedHashSet<>();
        for (ClientTokenEntity token : tokens) {
            userIds.add(token.getUserId());
        }
        Map<Long, String> displayNames = new LinkedHashMap<>();
        List<UserEntity> users = userMapper.selectList(new QueryWrapper<UserEntity>()
                .select("id", "display_name").in("id", userIds));
        for (UserEntity user : users) {
            displayNames.put(user.getId(), user.getDisplayName());
        }
        List<ApiKeyView> views = new ArrayList<>();
        for (ClientTokenEntity token : tokens) {
            List<String> serviceIds = "WHITELIST".equals(token.getScopeMode())
                    ? scopeMapper.selectServiceIds(token.getTenantId(), token.getId()).stream()
                            .map(String::valueOf).toList()
                    : List.of();
            views.add(new ApiKeyView(
                    token.getId(),
                    token.getName(),
                    token.getDescription(),
                    token.getTokenPrefix(),
                    token.getStatus(),
                    token.getScopeMode(),
                    token.getExpiresAt(),
                    token.getExpiresAt() == null,
                    serviceIds,
                    token.getLastUsedAt(),
                    token.getLastUsedIp(),
                    token.getUserId(),
                    displayNames.get(token.getUserId()),
                    token.getCreatedAt(),
                    token.getUpdatedAt()));
        }
        return views;
    }

    private void audit(
            Principal actor, String action, Long targetId, String targetName, Map<String, Object> detail) {
        auditService.record(AuditEvent.builder(actor.tenantId(), "CONSOLE", action)
                .userId(actor.userId())
                .userName(actor.username())
                .targetType("APIKEY")
                .targetId(targetId)
                .targetName(targetName)
                .requestId(TraceIdFilter.currentOrCreate())
                .detail(detail)
                .build());
    }

    private static List<Long> parseServiceIds(List<String> raw, List<ValidationError> errors) {
        if (raw == null) {
            return List.of();
        }
        LinkedHashSet<Long> ids = new LinkedHashSet<>();
        for (String value : raw) {
            try {
                long id = Long.parseLong(value == null ? "" : value.trim());
                if (id <= 0) {
                    throw new NumberFormatException("non-positive");
                }
                ids.add(id);
            } catch (NumberFormatException ex) {
                errors.add(new ValidationError("serviceIds", "serviceIds 含非法 ID: " + value));
            }
        }
        return List.copyOf(ids);
    }

    private static BizException validationErrors(List<ValidationError> errors) {
        return new BizException(
                ErrorCode.VALIDATION_ERROR,
                ErrorCode.VALIDATION_ERROR.defaultMessage(),
                ValidationErrors.data(errors));
    }

    private static String trim(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
