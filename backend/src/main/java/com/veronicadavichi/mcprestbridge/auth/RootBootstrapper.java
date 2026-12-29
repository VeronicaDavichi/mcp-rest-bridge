package com.veronicadavichi.mcprestbridge.auth;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.veronicadavichi.mcprestbridge.config.StartupGuard;
import com.veronicadavichi.mcprestbridge.infra.service.SnowflakeIdGenerator;
import com.veronicadavichi.mcprestbridge.infra.context.TenantContext;
import com.veronicadavichi.mcprestbridge.modules.tenant.entity.TenantEntity;
import com.veronicadavichi.mcprestbridge.modules.tenant.mapper.TenantMapper;
import com.veronicadavichi.mcprestbridge.modules.user.entity.UserEntity;
import com.veronicadavichi.mcprestbridge.modules.user.mapper.UserMapper;
import java.time.Clock;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * Creates the initial ROOT user in jwt mode when none exists (U9). Dev mode
 * skips this entirely; an existing ROOT makes MCP_ROOT_INIT_PASSWORD optional.
 */
@Component
public class RootBootstrapper implements ApplicationRunner {

    public static final String ROOT_USERNAME = "root";
    public static final long DEFAULT_TENANT_ID = 1L;
    private static final Logger log = LoggerFactory.getLogger(RootBootstrapper.class);

    private final StartupGuard startupGuard;
    private final UserMapper userMapper;
    private final TenantMapper tenantMapper;
    private final PasswordService passwordService;
    private final SnowflakeIdGenerator idGenerator;
    private final Clock clock;

    public RootBootstrapper(
            StartupGuard startupGuard,
            UserMapper userMapper,
            TenantMapper tenantMapper,
            PasswordService passwordService,
            SnowflakeIdGenerator idGenerator,
            Clock clock) {
        this.startupGuard = startupGuard;
        this.userMapper = userMapper;
        this.tenantMapper = tenantMapper;
        this.passwordService = passwordService;
        this.idGenerator = idGenerator;
        this.clock = clock;
    }

    @Override
    public void run(ApplicationArguments args) {
        if ("dev".equals(startupGuard.properties().authMode())) {
            return;
        }
        long existing = TenantContext.callUnscoped(() ->
                userMapper.selectCount(new QueryWrapper<UserEntity>().eq("role", "ROOT")));
        if (existing > 0) {
            return;
        }
        String rawPassword = startupGuard.properties().rootInitPassword();
        if (rawPassword == null || rawPassword.isBlank()) {
            throw new IllegalStateException(
                    "MCP_ROOT_INIT_PASSWORD is required when no ROOT user exists in jwt mode");
        }
        if (!passwordService.satisfiesPolicy(rawPassword)) {
            throw new IllegalStateException(
                    "MCP_ROOT_INIT_PASSWORD must satisfy the password policy (8..64 chars, letter + digit, no whitespace)");
        }
        TenantEntity tenant = tenantMapper.selectById(DEFAULT_TENANT_ID);
        if (tenant == null) {
            throw new IllegalStateException("default tenant (id=1) is missing; cannot bootstrap ROOT");
        }
        Instant now = clock.instant();
        UserEntity root = new UserEntity();
        root.setId(idGenerator.nextId());
        root.setTenantId(DEFAULT_TENANT_ID);
        root.setUsername(ROOT_USERNAME);
        root.setDisplayName("root");
        root.setRole("ROOT");
        root.setStatus("ACTIVE");
        root.setPasswordHash(passwordService.hash(rawPassword));
        root.setFailedAttempts(0);
        root.setAuthSource("LOCAL");
        root.setMustChangePassword(true);
        root.setCreatedAt(now);
        root.setCreatedBy(0L);
        root.setUpdatedAt(now);
        root.setUpdatedBy(0L);
        root.setVersion(0);
        root.setDeletedSeq(0L);
        TenantContext.callUnscoped(() -> userMapper.insert(root));
        log.info("Bootstrapped ROOT user (username=root, tenantId={}); password change is required on first login",
                DEFAULT_TENANT_ID);
    }
}
