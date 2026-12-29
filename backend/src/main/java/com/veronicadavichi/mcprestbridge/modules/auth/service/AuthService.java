package com.veronicadavichi.mcprestbridge.modules.auth.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.veronicadavichi.mcprestbridge.auth.AuthContext.Principal;
import com.veronicadavichi.mcprestbridge.auth.JwtService;
import com.veronicadavichi.mcprestbridge.auth.PasswordService;
import com.veronicadavichi.mcprestbridge.auth.UserStatusCache;
import com.veronicadavichi.mcprestbridge.common.BizException;
import com.veronicadavichi.mcprestbridge.common.ErrorCode;
import com.veronicadavichi.mcprestbridge.common.TraceIdFilter;
import com.veronicadavichi.mcprestbridge.common.ValidationError;
import com.veronicadavichi.mcprestbridge.common.ValidationErrors;
import com.veronicadavichi.mcprestbridge.config.StartupGuard;
import com.veronicadavichi.mcprestbridge.infra.dto.AuditEvent;
import com.veronicadavichi.mcprestbridge.infra.service.AuditService;
import com.veronicadavichi.mcprestbridge.infra.context.TenantContext;
import com.veronicadavichi.mcprestbridge.modules.auth.dto.ChangePasswordRequest;
import com.veronicadavichi.mcprestbridge.modules.auth.dto.LoginRequest;
import com.veronicadavichi.mcprestbridge.modules.auth.dto.LoginResponse;
import com.veronicadavichi.mcprestbridge.modules.auth.dto.MeResponse;
import com.veronicadavichi.mcprestbridge.modules.config.service.ConfigService;
import com.veronicadavichi.mcprestbridge.modules.tenant.entity.TenantEntity;
import com.veronicadavichi.mcprestbridge.modules.tenant.mapper.TenantMapper;
import com.veronicadavichi.mcprestbridge.modules.user.entity.UserEntity;
import com.veronicadavichi.mcprestbridge.modules.user.mapper.UserMapper;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AuthService {

    private static final int MAX_FAILED_ATTEMPTS = 5;
    private static final Duration LOCK_DURATION = Duration.ofMinutes(15);

    public record LoginResult(LoginResponse user, String token, int ttlMinutes) {
    }

    public record ChangePasswordResult(String token, int ttlMinutes) {
    }

    private final StartupGuard startupGuard;
    private final TenantMapper tenantMapper;
    private final UserMapper userMapper;
    private final PasswordService passwordService;
    private final JwtService jwtService;
    private final UserStatusCache userStatusCache;
    private final AuditService auditService;
    private final ConfigService configService;
    private final Clock clock;
    private final TransactionTemplate transactionTemplate;

    public AuthService(
            StartupGuard startupGuard,
            TenantMapper tenantMapper,
            UserMapper userMapper,
            PasswordService passwordService,
            JwtService jwtService,
            UserStatusCache userStatusCache,
            AuditService auditService,
            ConfigService configService,
            Clock clock,
            PlatformTransactionManager transactionManager) {
        this.startupGuard = startupGuard;
        this.tenantMapper = tenantMapper;
        this.userMapper = userMapper;
        this.passwordService = passwordService;
        this.jwtService = jwtService;
        this.userStatusCache = userStatusCache;
        this.auditService = auditService;
        this.configService = configService;
        this.clock = clock;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    public LoginResult login(LoginRequest request, String clientIp) {
        if ("dev".equals(startupGuard.properties().authMode())) {
            throw new BizException(ErrorCode.STATE_NOT_ALLOWED, "dev 模式不支持登录");
        }
        List<ValidationError> errors = new ArrayList<>();
        String tenantCode = trimLower(request == null ? null : request.getTenantCode());
        String username = trimLower(request == null ? null : request.getUsername());
        String password = request == null ? null : request.getPassword();
        if (tenantCode == null || tenantCode.length() > 50) {
            errors.add(new ValidationError("tenantCode", "租户编码长度必须为 1..50"));
        }
        if (username == null || username.length() > 64) {
            errors.add(new ValidationError("username", "用户名长度必须为 1..64"));
        }
        if (password == null || password.isEmpty() || password.length() > 64) {
            errors.add(new ValidationError("password", "密码长度必须为 1..64"));
        }
        if (!errors.isEmpty()) {
            throw validationErrors(errors);
        }
        TenantEntity tenant = TenantContext.callUnscoped(() -> tenantMapper.selectOne(
                new QueryWrapper<TenantEntity>().eq("code", tenantCode)));
        Instant now = clock.instant();
        if (tenant == null) {
            throw invalidCredentials();
        }
        if (!tenantActive(tenant, now)) {
            auditLoginFailure(tenant, null, username, "40100", clientIp);
            throw invalidCredentials();
        }
        long tenantId = tenant.getId();
        String loginUsername = username;
        String loginPassword = password;
        Instant loginNow = now;
        return TenantContext.callAs(tenantId,
                () -> loginInTenant(tenant, loginUsername, loginPassword, clientIp, loginNow));
    }

    private LoginResult loginInTenant(
            TenantEntity tenant, String username, String password, String clientIp, Instant now) {
        String finalUsername = username;
        UserEntity user = userMapper.selectOne(
                new QueryWrapper<UserEntity>().eq("username", finalUsername));
        if (user == null || !"ACTIVE".equals(user.getStatus())
                || user.getPasswordHash() == null || user.getPasswordHash().isBlank()) {
            auditLoginFailure(tenant, user, username, "40100", clientIp);
            throw invalidCredentials();
        }
        if (user.getLockedUntil() != null && user.getLockedUntil().isAfter(now)) {
            auditLoginFailure(tenant, user, username, "42301", clientIp);
            throw accountLocked();
        }
        boolean lockExpired = user.getLockedUntil() != null && !user.getLockedUntil().isAfter(now);
        if (!passwordService.matches(password, user.getPasswordHash())) {
            int attempts = (lockExpired || user.getFailedAttempts() == null ? 0 : user.getFailedAttempts()) + 1;
            boolean locked = attempts >= MAX_FAILED_ATTEMPTS;
            Instant lockedUntil = locked ? now.plus(LOCK_DURATION) : null;
            int finalAttempts = attempts;
            transactionTemplate.executeWithoutResult(status -> {
                user.setFailedAttempts(finalAttempts);
                user.setLockedUntil(lockedUntil);
                user.setUpdatedAt(now);
                user.setUpdatedBy(user.getId());
                user.setVersion(nextVersion(user.getVersion()));
                userMapper.updateById(user);
                auditLoginFailureInTx(tenant, user, username, locked ? "42301" : "40100", clientIp);
            });
            throw locked ? accountLocked() : invalidCredentials();
        }
        Instant nowForUpdate = now;
        transactionTemplate.executeWithoutResult(status -> {
            user.setFailedAttempts(0);
            user.setLockedUntil(null);
            user.setLastLoginAt(nowForUpdate);
            user.setLastLoginIp(clientIp == null ? null : truncate(clientIp, 45));
            user.setUpdatedAt(nowForUpdate);
            user.setUpdatedBy(user.getId());
            user.setVersion(nextVersion(user.getVersion()));
            userMapper.updateById(user);
            auditService.record(AuditEvent.builder(tenant.getId(), "CONSOLE", "AUTH_LOGIN")
                    .userId(user.getId())
                    .userName(user.getUsername())
                    .targetType("USER")
                    .targetId(user.getId())
                    .targetName(user.getUsername())
                    .requestId(TraceIdFilter.currentOrCreate())
                    .clientIp(clientIp)
                    .result("SUCCESS")
                    .detail(Map.of("userId", user.getId()))
                    .build());
        });
        userStatusCache.invalidateAndBroadcast(user.getId(), tenant.getId());
        int ttl = jwtService.ttlMinutes(tenant.getId());
        String token = jwtService.issue(user.getId(), tenant.getId(), user.getRole(), ttl);
        LoginResponse response = new LoginResponse(
                user.getId(),
                user.getUsername(),
                user.getDisplayName(),
                user.getRole(),
                tenant.getId(),
                tenant.getCode(),
                Boolean.TRUE.equals(user.getMustChangePassword()));
        return new LoginResult(response, token, ttl);
    }

    public void logout(Principal principal) {
        if (principal == null || !"CONSOLE".equals(principal.source())) {
            return;
        }
        TenantContext.runAs(principal.tenantId(), () -> transactionTemplate.executeWithoutResult(
                status -> auditService.record(
                        AuditEvent.builder(principal.tenantId(), "CONSOLE", "AUTH_LOGOUT")
                                .userId(principal.userId())
                                .userName(principal.username())
                                .targetType("USER")
                                .targetId(principal.userId())
                                .targetName(principal.username())
                                .requestId(TraceIdFilter.currentOrCreate())
                                .build())));
    }

    public MeResponse me(Principal principal) {
        String accessMode = configService.effective(principal.tenantId(), ConfigService.ACCESS_CHANGE_MODE);
        return new MeResponse(
                principal.userId(),
                principal.username(),
                principal.displayName(),
                principal.role(),
                principal.tenantId(),
                principal.tenantCode(),
                principal.mustChangePassword(),
                accessMode);
    }

    @Transactional
    public ChangePasswordResult changePassword(Principal principal, ChangePasswordRequest request) {
        if ("dev".equals(startupGuard.properties().authMode())) {
            throw new BizException(ErrorCode.STATE_NOT_ALLOWED, "dev 模式不支持修改密码");
        }
        UserEntity user = TenantContext.callAs(principal.tenantId(),
                () -> userMapper.selectById(principal.userId()));
        if (user == null) {
            throw new BizException(ErrorCode.UNAUTHORIZED, "未认证");
        }
        if (!"LOCAL".equals(user.getAuthSource()) || user.getPasswordHash() == null
                || user.getPasswordHash().isBlank()) {
            throw new BizException(ErrorCode.STATE_NOT_ALLOWED, "SSO 用户不支持修改密码");
        }
        List<ValidationError> errors = new ArrayList<>();
        String oldPassword = request == null ? null : request.getOldPassword();
        String newPassword = request == null ? null : request.getNewPassword();
        if (oldPassword == null || oldPassword.isEmpty()) {
            errors.add(new ValidationError("oldPassword", "旧密码不能为空"));
        }
        errors.addAll(passwordService.validatePolicy(newPassword, "newPassword"));
        if (!errors.isEmpty()) {
            throw validationErrors(errors);
        }
        if (!passwordService.matches(oldPassword, user.getPasswordHash())) {
            throw validationErrors(List.of(new ValidationError("oldPassword", "旧密码错误")));
        }
        if (newPassword.equals(oldPassword)) {
            throw validationErrors(List.of(new ValidationError("newPassword", "新密码不能与旧密码相同")));
        }
        if (newPassword.toLowerCase(Locale.ROOT).contains(user.getUsername().toLowerCase(Locale.ROOT))) {
            throw validationErrors(List.of(new ValidationError("newPassword", "新密码不能包含用户名")));
        }
        Instant now = clock.instant();
        user.setPasswordHash(passwordService.hash(newPassword));
        user.setMustChangePassword(false);
        user.setFailedAttempts(0);
        user.setLockedUntil(null);
        user.setUpdatedAt(now);
        user.setUpdatedBy(user.getId());
        user.setVersion(nextVersion(user.getVersion()));
        userMapper.updateById(user);
        auditService.record(AuditEvent.builder(principal.tenantId(), "CONSOLE", "AUTH_CHANGE_PASSWORD")
                .userId(user.getId())
                .userName(user.getUsername())
                .targetType("USER")
                .targetId(user.getId())
                .targetName(user.getUsername())
                .requestId(TraceIdFilter.currentOrCreate())
                .detail(Map.of("userId", user.getId()))
                .build());
        userStatusCache.invalidateAndBroadcast(user.getId(), principal.tenantId());
        int ttl = jwtService.ttlMinutes(principal.tenantId());
        String token = jwtService.issue(user.getId(), principal.tenantId(), user.getRole(), ttl);
        return new ChangePasswordResult(token, ttl);
    }

    private void auditLoginFailure(
            TenantEntity tenant, UserEntity user, String username, String errorCode, String clientIp) {
        TenantContext.runAs(tenant.getId(), () -> transactionTemplate.executeWithoutResult(
                status -> auditLoginFailureInTx(tenant, user, username, errorCode, clientIp)));
    }

    private void auditLoginFailureInTx(
            TenantEntity tenant, UserEntity user, String username, String errorCode, String clientIp) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("errorCode", errorCode);
        auditService.record(AuditEvent.builder(tenant.getId(), "CONSOLE", "AUTH_LOGIN")
                .userId(user == null ? null : user.getId())
                .userName(user == null ? username : user.getUsername())
                .targetType("USER")
                .targetId(user == null ? null : user.getId())
                .targetName(user == null ? username : user.getUsername())
                .requestId(TraceIdFilter.currentOrCreate())
                .clientIp(clientIp)
                .result("FAIL")
                .errorCode(errorCode)
                .detail(detail)
                .build());
    }

    private static boolean tenantActive(TenantEntity tenant, Instant now) {
        return "ACTIVE".equals(tenant.getStatus())
                && (tenant.getExpiresAt() == null || tenant.getExpiresAt().isAfter(now));
    }

    private static BizException invalidCredentials() {
        return new BizException(ErrorCode.UNAUTHORIZED, "用户名或密码错误");
    }

    private static BizException accountLocked() {
        return new BizException(ErrorCode.ACCOUNT_LOCKED, "账号已锁定，请稍后再试");
    }

    private static BizException validationErrors(List<ValidationError> errors) {
        return new BizException(
                ErrorCode.VALIDATION_ERROR,
                ErrorCode.VALIDATION_ERROR.defaultMessage(),
                ValidationErrors.data(errors));
    }

    private static String trimLower(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        return trimmed.isEmpty() ? null : trimmed.toLowerCase(Locale.ROOT);
    }

    private static int nextVersion(Integer version) {
        return (version == null ? 0 : version) + 1;
    }

    private static String truncate(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max);
    }
}
