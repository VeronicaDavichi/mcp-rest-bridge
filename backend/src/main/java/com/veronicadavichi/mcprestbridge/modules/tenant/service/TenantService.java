package com.veronicadavichi.mcprestbridge.modules.tenant.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.veronicadavichi.mcprestbridge.auth.AuthContext.Principal;
import com.veronicadavichi.mcprestbridge.auth.PasswordService;
import com.veronicadavichi.mcprestbridge.auth.UserStatusCache;
import com.veronicadavichi.mcprestbridge.common.BizException;
import com.veronicadavichi.mcprestbridge.common.ErrorCode;
import com.veronicadavichi.mcprestbridge.common.PageParams;
import com.veronicadavichi.mcprestbridge.common.PageResult;
import com.veronicadavichi.mcprestbridge.common.TextNormalizer;
import com.veronicadavichi.mcprestbridge.common.TraceIdFilter;
import com.veronicadavichi.mcprestbridge.common.ValidationError;
import com.veronicadavichi.mcprestbridge.common.ValidationErrors;
import com.veronicadavichi.mcprestbridge.infra.dto.AuditEvent;
import com.veronicadavichi.mcprestbridge.infra.service.AuditService;
import com.veronicadavichi.mcprestbridge.infra.service.SnowflakeIdGenerator;
import com.veronicadavichi.mcprestbridge.infra.context.TenantContext;
import com.veronicadavichi.mcprestbridge.modules.tenant.dto.TenantCreateRequest;
import com.veronicadavichi.mcprestbridge.modules.tenant.dto.TenantCreateResponse;
import com.veronicadavichi.mcprestbridge.modules.tenant.dto.TenantStatusResult;
import com.veronicadavichi.mcprestbridge.modules.tenant.dto.TenantUpdateRequest;
import com.veronicadavichi.mcprestbridge.modules.tenant.dto.TenantView;
import com.veronicadavichi.mcprestbridge.modules.tenant.entity.TenantEntity;
import com.veronicadavichi.mcprestbridge.modules.tenant.mapper.TenantMapper;
import com.veronicadavichi.mcprestbridge.modules.user.entity.UserEntity;
import com.veronicadavichi.mcprestbridge.modules.user.mapper.UserMapper;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class TenantService {

    private static final Pattern CODE_PATTERN = Pattern.compile("^[a-z0-9][a-z0-9-]{1,49}$");
    private static final Pattern USERNAME_PATTERN = Pattern.compile("^[a-z0-9][a-z0-9_.-]{2,63}$");
    private static final Set<String> STATUSES = Set.of("ACTIVE", "SUSPENDED");
    private static final long DEFAULT_TENANT_ID = 1L;

    private final TenantMapper tenantMapper;
    private final UserMapper userMapper;
    private final PasswordService passwordService;
    private final UserStatusCache userStatusCache;
    private final SnowflakeIdGenerator idGenerator;
    private final AuditService auditService;
    private final Clock clock;

    public TenantService(
            TenantMapper tenantMapper,
            UserMapper userMapper,
            PasswordService passwordService,
            UserStatusCache userStatusCache,
            SnowflakeIdGenerator idGenerator,
            AuditService auditService,
            Clock clock) {
        this.tenantMapper = tenantMapper;
        this.userMapper = userMapper;
        this.passwordService = passwordService;
        this.userStatusCache = userStatusCache;
        this.idGenerator = idGenerator;
        this.auditService = auditService;
        this.clock = clock;
    }

    public PageResult<TenantView> list(String keyword, String status, PageParams params) {
        List<ValidationError> errors = new ArrayList<>();
        String normalizedStatus = validateStatusFilter(status, errors);
        if (!errors.isEmpty()) {
            throw validationErrors(errors);
        }
        QueryWrapper<TenantEntity> query = new QueryWrapper<>();
        if (normalizedStatus != null) {
            query.eq("status", normalizedStatus);
        }
        if (keyword != null && !keyword.isBlank()) {
            String keywordTrim = keyword.trim();
            String keywordLower = keywordTrim.toLowerCase(Locale.ROOT);
            String keywordNorm = TextNormalizer.normalize(keywordTrim);
            query.and(w -> w.like("code", keywordLower).or().like("name_norm", keywordNorm));
        }
        query.orderByDesc("created_at", "id");
        Page<TenantEntity> page = new Page<>(params.page(), params.pageSize());
        tenantMapper.selectPage(page, query);
        List<TenantView> items = page.getRecords().stream().map(TenantService::toView).toList();
        return PageResult.of(items, page.getTotal(), params);
    }

    @Transactional
    public TenantCreateResponse create(TenantCreateRequest request, Principal actor) {
        if (request == null) {
            throw validationErrors(List.of(new ValidationError("body", "请求体不能为空")));
        }
        Instant now = clock.instant();
        List<ValidationError> errors = new ArrayList<>();
        String code = trimLower(request.getCode());
        if (code == null || !CODE_PATTERN.matcher(code).matches()) {
            errors.add(new ValidationError("code", "租户编码须为 2..50 位小写字母/数字/连字符"));
        }
        String name = trim(request.getName());
        if (name == null || name.codePointCount(0, name.length()) > 100) {
            errors.add(new ValidationError("name", "租户名称长度必须为 1..100"));
        }
        if (request.getExpiresAt() != null && !request.getExpiresAt().isAfter(now)) {
            errors.add(new ValidationError("expiresAt", "过期时间必须晚于当前时间"));
        }
        String adminUsernameRaw = trim(request.getAdminUsername());
        String adminUsername = trimLower(request.getAdminUsername());
        String adminPassword = request.getAdminPassword();
        boolean hasAdminUsername = adminUsernameRaw != null;
        boolean hasAdminPassword = adminPassword != null && !adminPassword.isEmpty();
        if (hasAdminUsername != hasAdminPassword) {
            errors.add(new ValidationError("adminUsername", "adminUsername 与 adminPassword 必须同时提供"));
        }
        if (hasAdminUsername) {
            if (adminUsername == null || !USERNAME_PATTERN.matcher(adminUsername).matches()) {
                errors.add(new ValidationError("adminUsername", "用户名须为 3..64 位小写字母/数字/_.-"));
            }
            errors.addAll(passwordService.validatePolicy(adminPassword, "adminPassword"));
        }
        if (!errors.isEmpty()) {
            throw validationErrors(errors);
        }
        String nameNorm = TextNormalizer.normalize(name);
        if (tenantMapper.selectCount(new QueryWrapper<TenantEntity>().eq("code", code)) > 0) {
            throw new BizException(ErrorCode.DUPLICATE, "租户编码已存在");
        }
        if (tenantMapper.selectCount(new QueryWrapper<TenantEntity>().eq("name_norm", nameNorm)) > 0) {
            throw new BizException(ErrorCode.DUPLICATE, "租户名称已存在");
        }
        TenantEntity tenant = new TenantEntity();
        tenant.setId(idGenerator.nextId());
        tenant.setCode(code);
        tenant.setName(name);
        tenant.setNameNorm(nameNorm);
        tenant.setStatus("ACTIVE");
        tenant.setExpiresAt(request.getExpiresAt());
        tenant.setRouteMode("SHARED_TABLE");
        tenant.setCreatedAt(now);
        tenant.setCreatedBy(actor.userId());
        tenant.setUpdatedAt(now);
        tenant.setUpdatedBy(actor.userId());
        tenant.setVersion(0);
        tenant.setDeletedSeq(0L);
        Long adminUserId = null;
        try {
            tenantMapper.insert(tenant);
            if (hasAdminUsername) {
                UserEntity admin = new UserEntity();
                admin.setId(idGenerator.nextId());
                admin.setTenantId(tenant.getId());
                admin.setUsername(adminUsername);
                admin.setDisplayName(adminUsernameRaw);
                admin.setRole("SUPER_ADMIN");
                admin.setStatus("ACTIVE");
                admin.setPasswordHash(passwordService.hash(adminPassword));
                admin.setFailedAttempts(0);
                admin.setAuthSource("LOCAL");
                admin.setMustChangePassword(true);
                admin.setCreatedAt(now);
                admin.setCreatedBy(actor.userId());
                admin.setUpdatedAt(now);
                admin.setUpdatedBy(actor.userId());
                admin.setVersion(0);
                admin.setDeletedSeq(0L);
                TenantContext.callUnscoped(() -> userMapper.insert(admin));
                adminUserId = admin.getId();
            }
        } catch (DuplicateKeyException ex) {
            throw new BizException(ErrorCode.DUPLICATE, "租户编码或名称已存在");
        }
        audit(actor, "TENANT_CREATE", tenant.getId(), name,
                Map.of("id", tenant.getId(), "code", code, "version", 0));
        if (adminUserId != null) {
            audit(actor, "USER_CREATE", adminUserId, adminUsername,
                    Map.of("id", adminUserId, "name", adminUsername, "role", "SUPER_ADMIN",
                            "userId", adminUserId));
        }
        return new TenantCreateResponse(
                tenant.getId(), code, name, "ACTIVE", tenant.getExpiresAt(), 0,
                now, now, adminUserId);
    }

    @Transactional
    public TenantView update(long id, TenantUpdateRequest request, Principal actor) {
        TenantEntity current = requireTenant(id);
        if (request == null) {
            throw validationErrors(List.of(new ValidationError("body", "请求体不能为空")));
        }
        if (request.isCodeProvided()) {
            throw validationErrors(List.of(new ValidationError("code", "租户编码不可修改")));
        }
        if (request.getVersion() == null
                || request.getVersion().intValue() != current.getVersion().intValue()) {
            throw conflict(toView(requireTenant(id)));
        }
        Instant now = clock.instant();
        List<ValidationError> errors = new ArrayList<>();
        String name = null;
        if (request.isNameProvided()) {
            name = trim(request.getName());
            if (name == null || name.codePointCount(0, name.length()) > 100) {
                errors.add(new ValidationError("name", "租户名称长度必须为 1..100"));
            }
        }
        if (request.isExpiresAtProvided() && request.getExpiresAt() != null
                && !request.getExpiresAt().isAfter(now)) {
            errors.add(new ValidationError("expiresAt", "过期时间必须晚于当前时间"));
        }
        if (!errors.isEmpty()) {
            throw validationErrors(errors);
        }
        if (name != null) {
            String nameNorm = TextNormalizer.normalize(name);
            if (tenantMapper.selectCount(new QueryWrapper<TenantEntity>()
                    .eq("name_norm", nameNorm).ne("id", id)) > 0) {
                throw new BizException(ErrorCode.DUPLICATE, "租户名称已存在");
            }
            current.setName(name);
            current.setNameNorm(nameNorm);
        }
        if (request.isExpiresAtProvided()) {
            current.setExpiresAt(request.getExpiresAt());
        }
        current.setUpdatedAt(now);
        current.setUpdatedBy(actor.userId());
        try {
            if (tenantMapper.updateById(current) == 0) {
                throw conflict(toView(requireTenant(id)));
            }
        } catch (DuplicateKeyException ex) {
            throw new BizException(ErrorCode.DUPLICATE, "租户名称已存在");
        }
        TenantEntity updated = requireTenant(id);
        audit(actor, "TENANT_UPDATE", id, updated.getName(),
                Map.of("id", id, "name", updated.getName(), "version", updated.getVersion()));
        return toView(updated);
    }

    @Transactional
    public TenantStatusResult setStatus(long id, String rawStatus, Principal actor) {
        String status = trimUpper(rawStatus);
        if (status == null || !STATUSES.contains(status)) {
            throw validationErrors(List.of(new ValidationError(
                    "status", "status 必须为 ACTIVE 或 SUSPENDED")));
        }
        TenantEntity current = requireTenant(id);
        if (id == DEFAULT_TENANT_ID && "SUSPENDED".equals(status)) {
            throw new BizException(ErrorCode.FORBIDDEN, "默认租户不可停用");
        }
        if (status.equals(current.getStatus())) {
            return new TenantStatusResult(id, status, current.getVersion());
        }
        Instant now = clock.instant();
        current.setStatus(status);
        current.setUpdatedAt(now);
        current.setUpdatedBy(actor.userId());
        if (tenantMapper.updateById(current) == 0) {
            throw conflict(toView(requireTenant(id)));
        }
        TenantEntity updated = requireTenant(id);
        userStatusCache.invalidateTenantAndBroadcast(id);
        audit(actor, "TENANT_STATUS", id, updated.getName(),
                Map.of("id", id, "name", updated.getName(), "status", status,
                        "version", updated.getVersion()));
        return new TenantStatusResult(id, status, updated.getVersion());
    }

    private TenantEntity requireTenant(long id) {
        TenantEntity tenant = tenantMapper.selectById(id);
        if (tenant == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "租户不存在");
        }
        return tenant;
    }

    private static TenantView toView(TenantEntity tenant) {
        return new TenantView(
                tenant.getId(), tenant.getCode(), tenant.getName(), tenant.getStatus(),
                tenant.getExpiresAt(), tenant.getVersion(), tenant.getCreatedAt(), tenant.getUpdatedAt());
    }

    private void audit(
            Principal actor, String action, Long targetId, String targetName, Map<String, Object> detail) {
        auditService.record(AuditEvent.builder(actor.tenantId(), "CONSOLE", action)
                .userId(actor.userId())
                .userName(actor.username())
                .targetType(action.startsWith("TENANT") ? "TENANT" : "USER")
                .targetId(targetId)
                .targetName(targetName)
                .requestId(TraceIdFilter.currentOrCreate())
                .detail(detail)
                .build());
    }

    private static String validateStatusFilter(String raw, List<ValidationError> errors) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String value = raw.trim().toUpperCase(Locale.ROOT);
        if (!STATUSES.contains(value)) {
            errors.add(new ValidationError("status", "status 必须为 ACTIVE 或 SUSPENDED"));
            return null;
        }
        return value;
    }

    private static BizException conflict(TenantView current) {
        return new BizException(
                ErrorCode.CONFLICT, ErrorCode.CONFLICT.defaultMessage(), Map.of("current", current));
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

    private static String trimLower(String raw) {
        String trimmed = trim(raw);
        return trimmed == null ? null : trimmed.toLowerCase(Locale.ROOT);
    }

    private static String trimUpper(String raw) {
        String trimmed = trim(raw);
        return trimmed == null ? null : trimmed.toUpperCase(Locale.ROOT);
    }
}
