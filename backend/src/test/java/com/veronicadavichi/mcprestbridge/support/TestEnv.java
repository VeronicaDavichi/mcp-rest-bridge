package com.veronicadavichi.mcprestbridge.support;

import com.veronicadavichi.mcprestbridge.config.StartupGuard;
import java.nio.file.Path;
import java.util.Set;
import org.springframework.mock.env.MockEnvironment;

/** Minimal valid environment for integration tests that only need the config gate. */
public final class TestEnv {

    public static final String JWT_SECRET = "0123456789abcdef0123456789abcdef";

    private TestEnv() {
    }

    public static StartupGuard guard(
            String dialect, String jdbcUrl, String username, String password, Path storageRoot) {
        MockEnvironment environment = new MockEnvironment();
        environment.setProperty("MCP_DB_DIALECT", dialect);
        environment.setProperty("MCP_DB_URL", jdbcUrl);
        environment.setProperty("MCP_DB_USERNAME", username);
        environment.setProperty("MCP_DB_PASSWORD", password);
        environment.setProperty("MCP_REDIS_HOST", "localhost");
        environment.setProperty("SNOWFLAKE_WORKER_ID", "1");
        environment.setProperty("MCP_JWT_SECRET", JWT_SECRET);
        environment.setProperty("MCP_STORAGE_LOCAL_ROOT", storageRoot.toString());
        StartupGuard guard = new StartupGuard(environment, Set.of());
        guard.afterPropertiesSet();
        return guard;
    }
}
