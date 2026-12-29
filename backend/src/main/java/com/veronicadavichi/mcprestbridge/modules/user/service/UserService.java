package com.veronicadavichi.mcprestbridge.modules.user.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.veronicadavichi.mcprestbridge.auth.AuthContext.Principal;
import com.veronicadavichi.mcprestbridge.auth.PasswordService;
import com.veronicadavichi.mcprestbridge.auth.UserStatusCache;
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
import com.veronicadavichi.mcprestbridge.modules.access.mapper.ClientTokenMapper;
import com.veronicadavichi.mcprestbridge.modules.user.dto.PasswordResetRequest;
import com.veronicadavichi.mcprestbridge.modules.user.dto.PasswordResetResponse;
import com.veronicadavichi.mcprestbridge.modules.user.dto.UserCreateRequest;
import com.veronicadavichi.mcprestbridge.modules.user.dto.UserCreateResponse;
import com.veronicadavichi.mcprestbridge.modules.user.dto.UserStatusResult;
import com.veronicadavichi.mcprestbridge.modules.user.dto.UserUpdateRequest;
import com.veronicadavichi.mcprestbridge.modules.user.dto.UserView;
import com.veronicadavichi.mcprestbridge.modules.user.entity.UserEntity;
import com.veronicadavichi.mcprestbridge.modules.user.mapper.UserMapper;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class UserService {

    private static final Pattern USERNAME_PATTERN = Pattern.compile("^[a-z0-9][a-z0-9_.-]{2,63}$");
    private static final Set<String> ROLES = Set.of("ROOT", "SUPER_ADMIN", "ADMIN", "USER");
    private static final Set<String> WRITABLE_ROLES = Set.of("ADMIN", "USER");
    private static final Set<String> STATUSES = Set.of("ACTIVE", "DISABLED");

    private final UserMapper userMapper;
    private final ClientTokenMapper tokenMapper;
    private final PasswordService passwordService;
    private final UserStatusCache userStatusCache;
    private final SnowflakeIdGenerator idGenerator;
    private final AuditService auditService;
    private final Clock clock;

    public UserService(
            UserMapper userMapper,
            ClientTokenMapper tokenMapper,
            PasswordService passwordService,
            UserStatusCache userStatusCache,
            SnowflakeIdGenerator idGenerator,
            AuditService auditService,
            Clock clock) {
        this.userMapper = userMapper;
        this.tokenMapper = tokenMapper;
        this.passwordService = passwordService;
        this.userStatusCache = userStatusCache;
        this.idGenerator = idGenerator;
        this.auditService = auditService;
        this.clock = clock;
    }

    public PageResult<UserView> list(String keyword, String role, String status, PageParams params) {
        List<ValidationError> errors = new ArrayList<>();
        String roleFilter = filterValue(role, ROLES, "role", errors);
        String statusFilter = filterValue(status, STATUSES, "status", errors);
        if (!errors.isEmpty()) {
            throw validationErrors(errors);
        }
        QueryWrapper<UserEntity> query = new QueryWrapper<>();
        if (roleFilter != null) {
            query.eq("role", roleFilter);
        }
        if (statusFilter != null) {
            query.eq("status", statusFilter);
        }
        if (keyword != null && !keyword.isBlank()) {
            String kw = keyword.trim();
            String kwLower = kw.toLowerCase(Locale.ROOT);
            query.and(w -> w.like("username", kwLower).or().like("display_name", kw).or().like("email", kw));
        }
        query.orderByDesc("created_at", "id");
        Page<UserEntity> page = new Page<>(params.page(), params.pageSize());
        userMapper.selectPage(page, query);
        List<UserView> items = page.getRecords().stream().map(UserService::toView).toList();
        return PageResult.of(items, page.getTotal(), params);
    }

    @Transactional
    public UserCreateResponse create(UserCreateRequest request, Principal actor) {
        if (request == null) {
            throw validationErrors(List.of(new ValidationError("body", "请求体不能为空")));
        }
        Instant now = clock.instant();
        List<ValidationError> errors = new ArrayList<>();
        String username = trimLower(request.getUsername());
        if (username == null || !USERNAME_PATTERN.matcher(username).matches()) {
            errors.add(new ValidationError("username", "用户名须为 3..64 位小写字母/数字/_.-"));
        }
        String displayName = trim(request.getDisplayName());
        if (displayName == null || displayName.codePointCount(0, displayName.length()) > 64) {
            errors.add(new ValidationError("displayName", "显示名长度必须为 1..64"));
        }
        String role = trimUpper(request.getRole());
        if (role == null || !WRITABLE_ROLES.contains(role)) {
            errors.add(new ValidationError("role", "role 必须为 ADMIN 或 USER"));
        }
        String email = normalizeEmail(request.getEmail(), errors);
        String providedPassword = request.getPassword();
        boolean generate = providedPassword == null || providedPassword.isEmpty();
        if (!generate) {
            errors.addAll(passwordService.validatePolicy(providedPassword, "password"));
        }
        if (!errors.isEmpty()) {
            throw validationErrors(errors);
        }
        if (userMapper.selectCount(new QueryWrapper<UserEntity>().eq("username", username)) > 0) {
            throw new BizException(ErrorCode.DUPLICATE, "用户名已存在");
        }
        String temporaryPassword = generate ? passwordService.temporaryPassword() : null;
        String rawPassword = generate ? temporaryPassword : providedPassword;
        UserEntity user = new UserEntity();
        user.setId(idGenerator.nextId());
        user.setTenantId(actor.tenantId());
        user.setUsername(username);
        user.setDisplayName(displayName);
        user.setRole(role);
        user.setStatus("ACTIVE");
        user.setEmail(email);
        user.setPasswordHash(passwordService.hash(rawPassword));
        user.setFailedAttempts(0);
        user.setAuthSource("LOCAL");
        user.setMustChangePassword(true);
        user.setCreatedAt(now);
        user.setCreatedBy(actor.userId());
        user.setUpdatedAt(now);
        user.setUpdatedBy(actor.userId());
        user.setVersion(0);
        user.setDeletedSeq(0L);
        try {
            TenantContext.callUnscoped(() -> userMapper.insert(user));
        } catch (DuplicateKeyException ex) {
            throw new BizException(ErrorCode.DUPLICATE, "用户名已存在");
        }
        audit(actor, "USER_CREATE", user.getId(), username,
                Map.of("id", user.getId(), "name", username, "role", role, "userId", user.getId()));
        return new UserCreateResponse(
                user.getId(), username, displayName, role, "ACTIVE", email, true,
                null, now, now, 0, temporaryPassword);
    }

    @Transactional
    public UserView update(long id, UserUpdateRequest request, Principal actor) {
        UserEntity target = requireUser(id);
        if ("ROOT".equals(target.getRole())) {
            throw new BizException(ErrorCode.FORBIDDEN, "ROOT 用户不可操作");
        }
        if (request == null) {
            throw validationErrors(List.of(new ValidationError("body", "请求体不能为空")));
        }
        if (!request.isDisplayNameProvided() && !request.isEmailProvided() && !request.isRoleProvided()) {
            throw validationErrors(List.of(new ValidationError(
                    "_global", "至少提供 displayName、email 或 role")));
        }
        Instant now = clock.instant();
        List<ValidationError> errors = new ArrayList<>();
        String displayName = null;
        if (request.isDisplayNameProvided()) {
            displayName = trim(request.getDisplayName());
            if (displayName == null || displayName.codePointCount(0, displayName.length()) > 64) {
                errors.add(new ValidationError("displayName", "显示名长度必须为 1..64"));
            }
        }
        String email = null;
        if (request.isEmailProvided()) {
            email = normalizeEmail(request.getEmail(), errors);
        }
        String role = null;
        if (request.isRoleProvided()) {
            role = trimUpper(request.getRole());
            if (role == null || !WRITABLE_ROLES.contains(role)) {
                errors.add(new ValidationError("role", "role 必须为 ADMIN 或 USER"));
            }
        }
        if (!errors.isEmpty()) {
            throw validationErrors(errors);
        }
        if (role != null && !role.equals(target.getRole()) && id == actor.userId()) {
            throw new BizException(ErrorCode.STATE_NOT_ALLOWED, "不能修改自己的角色");
        }
        if (displayName != null) {
            target.setDisplayName(displayName);
        }
        if (request.isEmailProvided()) {
            target.setEmail(email);
        }
        if (role != null) {
            target.setRole(role);
        }
        target.setUpdatedAt(now);
        target.setUpdatedBy(actor.userId());
        target.setVersion(nextVersion(target.getVersion()));
        userMapper.updateById(target);
        userStatusCache.invalidateAndBroadcast(id, actor.tenantId());
        UserEntity updated = requireUser(id);
        audit(actor, "USER_UPDATE", id, updated.getUsername(),
                Map.of("id", id, "name", updated.getUsername(), "role", updated.getRole()));
        return toView(updated);
    }

    @Transactional
    public UserStatusResult setStatus(long id, String rawStatus, Principal actor) {
        String status = trimUpper(rawStatus);
        if (status == null || !STATUSES.contains(status)) {
            throw validationErrors(List.of(new ValidationError(
                    "status", "status 必须为 ACTIVE 或 DISABLED")));
        }
        UserEntity target = requireUser(id);
        if ("ROOT".equals(target.getRole())) {
            throw new BizException(ErrorCode.FORBIDDEN, "ROOT 用户不可操作");
        }
        if (id == actor.userId()) {
            throw new BizException(ErrorCode.STATE_NOT_ALLOWED, "不能停用自己");
        }
        if (status.equals(target.getStatus())) {
            return new UserStatusResult(id, status, target.getVersion());
        }
        Instant now = clock.instant();
        target.setStatus(status);
        target.setUpdatedAt(now);
        target.setUpdatedBy(actor.userId());
        target.setVersion(nextVersion(target.getVersion()));
        userMapper.updateById(target);
        if ("DISABLED".equals(status)) {
            tokenMapper.disableByUser(
                    target.getTenantId(), id, Timestamp.from(now), actor.userId());
        }
        userStatusCache.invalidateAndBroadcast(id, actor.tenantId());
        audit(actor, "USER_STATUS", id, target.getUsername(),
                Map.of("id", id, "name", target.getUsername(), "status", status));
        return new UserStatusResult(id, status, target.getVersion());
    }

    @Transactional
    public PasswordResetResponse resetPassword(long id, PasswordResetRequest request, Principal actor) {
        UserEntity target = requireUser(id);
        if ("ROOT".equals(target.getRole())) {
            throw new BizException(ErrorCode.FORBIDDEN, "ROOT 用户不可操作");
        }
        if (!"LOCAL".equals(target.getAuthSource())
                || target.getPasswordHash() == null || target.getPasswordHash().isBlank()) {
            throw new BizException(ErrorCode.STATE_NOT_ALLOWED, "SSO 用户不支持重置密码");
        }
        String provided = request == null ? null : request.getPassword();
        boolean generate = provided == null || provided.isEmpty();
        if (!generate) {
            List<ValidationError> errors = passwordService.validatePolicy(provided, "password");
            if (!errors.isEmpty()) {
                throw validationErrors(errors);
            }
        }
        String temporaryPassword = generate ? passwordService.temporaryPassword() : null;
        String rawPassword = generate ? temporaryPassword : provided;
        Instant now = clock.instant();
        target.setPasswordHash(passwordService.hash(rawPassword));
        target.setMustChangePassword(true);
        target.setFailedAttempts(0);
        target.setLockedUntil(null);
        target.setUpdatedAt(now);
        target.setUpdatedBy(actor.userId());
        target.setVersion(nextVersion(target.getVersion()));
        userMapper.updateById(target);
        userStatusCache.invalidateAndBroadcast(id, actor.tenantId());
        audit(actor, "USER_PASSWORD_RESET", id, target.getUsername(),
                Map.of("id", id, "name", target.getUsername(), "userId", id));
        return new PasswordResetResponse(id, temporaryPassword);
    }

    private UserEntity requireUser(long id) {
        UserEntity user = userMapper.selectById(id);
        if (user == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "用户不存在");
        }
        return user;
    }

    private static UserView toView(UserEntity user) {
        return new UserView(
                user.getId(), user.getUsername(), user.getDisplayName(), user.getRole(),
                user.getStatus(), user.getEmail(),
                Boolean.TRUE.equals(user.getMustChangePassword()),
                user.getLastLoginAt(), user.getCreatedAt(), user.getUpdatedAt(), user.getVersion());
    }

    private void audit(
            Principal actor, String action, Long targetId, String targetName, Map<String, Object> detail) {
        auditService.record(AuditEvent.builder(actor.tenantId(), "CONSOLE", action)
                .userId(actor.userId())
                .userName(actor.username())
                .targetType("USER")
                .targetId(targetId)
                .targetName(targetName)
                .requestId(TraceIdFilter.currentOrCreate())
                .detail(detail)
                .build());
    }

    private String normalizeEmail(String raw, List<ValidationError> errors) {
        String email = trim(raw);
        if (email == null) {
            return null;
        }
        if (email.length() > 128) {
            errors.add(new ValidationError("email", "邮箱长度不能超过 128"));
            return null;
        }
        return email;
    }

    private static String filterValue(
            String raw, Set<String> allowed, String field, List<ValidationError> errors) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String value = raw.trim().toUpperCase(Locale.ROOT);
        if (!allowed.contains(value)) {
            errors.add(new ValidationError(field, field + " 取值非法"));
            return null;
        }
        return value;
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

    private static int nextVersion(Integer version) {
        return (version == null ? 0 : version) + 1;
    }
}
