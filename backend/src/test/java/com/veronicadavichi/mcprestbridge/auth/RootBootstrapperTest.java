package com.veronicadavichi.mcprestbridge.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.veronicadavichi.mcprestbridge.config.EnvProperties;
import com.veronicadavichi.mcprestbridge.config.StartupGuard;
import com.veronicadavichi.mcprestbridge.infra.service.SnowflakeIdGenerator;
import com.veronicadavichi.mcprestbridge.modules.tenant.entity.TenantEntity;
import com.veronicadavichi.mcprestbridge.modules.tenant.mapper.TenantMapper;
import com.veronicadavichi.mcprestbridge.modules.user.entity.UserEntity;
import com.veronicadavichi.mcprestbridge.modules.user.mapper.UserMapper;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class RootBootstrapperTest {

    private final StartupGuard guard = mock(StartupGuard.class);
    private final EnvProperties props = mock(EnvProperties.class);
    private final UserMapper userMapper = mock(UserMapper.class);
    private final TenantMapper tenantMapper = mock(TenantMapper.class);
    private final SnowflakeIdGenerator idGenerator = mock(SnowflakeIdGenerator.class);
    private final Clock clock = Clock.fixed(Instant.parse("2026-02-02T03:04:05Z"), ZoneOffset.UTC);

    private RootBootstrapper bootstrapper() {
        when(guard.properties()).thenReturn(props);
        return new RootBootstrapper(guard, userMapper, tenantMapper, new PasswordService(), idGenerator, clock);
    }

    @Test
    void devModeSkipsBootstrap() {
        when(props.authMode()).thenReturn("dev");
        bootstrapper().run(null);
        verify(userMapper, never()).selectCount(any());
        verify(userMapper, never()).insert(any(UserEntity.class));
    }

    @Test
    void jwtModeWithoutRootRequiresPolicyCompliantPassword() {
        when(props.authMode()).thenReturn("jwt");
        when(userMapper.selectCount(any())).thenReturn(0L);
        when(props.rootInitPassword()).thenReturn(null);
        assertThatThrownBy(() -> bootstrapper().run(null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("MCP_ROOT_INIT_PASSWORD");
        verify(userMapper, never()).insert(any(UserEntity.class));

        when(props.rootInitPassword()).thenReturn("short");
        assertThatThrownBy(() -> bootstrapper().run(null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("password policy");
        verify(userMapper, never()).insert(any(UserEntity.class));
    }

    @Test
    void existingRootIgnoresEnvironmentPassword() {
        when(props.authMode()).thenReturn("jwt");
        when(userMapper.selectCount(any())).thenReturn(1L);
        when(props.rootInitPassword()).thenReturn(null);
        bootstrapper().run(null);
        verify(userMapper, never()).insert(any(UserEntity.class));
        verify(tenantMapper, never()).selectById(any());
    }

    @Test
    void createsRootWithMustChangePasswordInDefaultTenant() {
        when(props.authMode()).thenReturn("jwt");
        when(userMapper.selectCount(any())).thenReturn(0L);
        when(props.rootInitPassword()).thenReturn("RootPass12345");
        TenantEntity tenant = new TenantEntity();
        tenant.setId(1L);
        when(tenantMapper.selectById(1L)).thenReturn(tenant);
        when(idGenerator.nextId()).thenReturn(4242L);
        bootstrapper().run(null);

        ArgumentCaptor<UserEntity> captor = ArgumentCaptor.forClass(UserEntity.class);
        verify(userMapper).insert(captor.capture());
        UserEntity root = captor.getValue();
        assertThat(root.getId()).isEqualTo(4242L);
        assertThat(root.getTenantId()).isEqualTo(1L);
        assertThat(root.getUsername()).isEqualTo("root");
        assertThat(root.getRole()).isEqualTo("ROOT");
        assertThat(root.getStatus()).isEqualTo("ACTIVE");
        assertThat(root.getAuthSource()).isEqualTo("LOCAL");
        assertThat(root.getMustChangePassword()).isTrue();
        assertThat(root.getPasswordHash()).startsWith("$2a$12$");
        assertThat(root.getCreatedAt()).isEqualTo(Instant.parse("2026-02-02T03:04:05Z"));
        assertThat(new PasswordService().matches("RootPass12345", root.getPasswordHash())).isTrue();
    }
}
