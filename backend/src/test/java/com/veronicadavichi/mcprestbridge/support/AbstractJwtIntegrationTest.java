package com.veronicadavichi.mcprestbridge.support;

import com.veronicadavichi.mcprestbridge.auth.ApiKeyAuthenticator;
import com.veronicadavichi.mcprestbridge.auth.JwtService;
import com.veronicadavichi.mcprestbridge.auth.PasswordService;
import com.veronicadavichi.mcprestbridge.auth.UserStatusCache;
import com.veronicadavichi.mcprestbridge.config.JacksonConfig;
import com.veronicadavichi.mcprestbridge.mcp.runtime.McpBundleManager;
import com.veronicadavichi.mcprestbridge.modules.config.service.ConfigService;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Full-stack fixture for 009 auth tests: a dedicated {@code jwt} context with
 * its own containers so the dev-mode fixtures of 002~013 keep working.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
public abstract class AbstractJwtIntegrationTest {

    public static final String ROOT_PASSWORD = "RootPass12345";
    public static final String ROOT_USERNAME = "root";
    protected static final String TEST_DIALECT = resolveDialect();
    protected static final JsonMapper JSON = JacksonConfig.mapperForTests();

    private static final MySQLContainer<?> MYSQL = "mysql".equals(TEST_DIALECT) ? startMysql() : null;
    private static final PostgreSQLContainer<?> POSTGRES =
            "postgresql".equals(TEST_DIALECT) ? startPostgres() : null;
    private static final GenericContainer<?> REDIS =
            new GenericContainer<>("redis:7.4-alpine").withExposedPorts(6379);
    private static final Path STORAGE_ROOT = createStorageRoot();

    static {
        REDIS.start();
        Runtime.getRuntime().addShutdownHook(new Thread(AbstractJwtIntegrationTest::stopContainers));
    }

    @LocalServerPort
    protected int port;

    @Autowired
    protected MockMvc mockMvc;

    @Autowired
    protected DataSource dataSource;

    @Autowired
    protected PasswordService passwordService;

    @Autowired
    protected UserStatusCache userStatusCache;

    @Autowired
    protected JwtService jwtService;

    @Autowired
    protected ApiKeyAuthenticator apiKeyAuthenticator;

    @Autowired
    protected ConfigService configService;

    @Autowired(required = false)
    private McpBundleManager mcpBundleManager;

    private static volatile String rootHash;

    @DynamicPropertySource
    static void registerProperties(DynamicPropertyRegistry registry) {
        registry.add("MCP_DB_DIALECT", () -> TEST_DIALECT);
        registry.add("MCP_DB_URL", () -> TEST_DIALECT.equals("mysql")
                ? withUtc(MYSQL.getJdbcUrl())
                : POSTGRES.getJdbcUrl());
        registry.add("MCP_DB_USERNAME", () -> TEST_DIALECT.equals("mysql")
                ? MYSQL.getUsername()
                : POSTGRES.getUsername());
        registry.add("MCP_DB_PASSWORD", () -> TEST_DIALECT.equals("mysql")
                ? MYSQL.getPassword()
                : POSTGRES.getPassword());
        registry.add("MCP_DB_POOL_MAX", () -> "8");
        registry.add("MCP_REDIS_HOST", REDIS::getHost);
        registry.add("MCP_REDIS_PORT", () -> String.valueOf(REDIS.getMappedPort(6379)));
        registry.add("MCP_SESSION_STORE", () -> "redis");
        registry.add("MCP_AUTH_MODE", () -> "jwt");
        registry.add("MCP_JWT_SECRET", () -> TestEnv.JWT_SECRET);
        registry.add("MCP_ROOT_INIT_PASSWORD", () -> ROOT_PASSWORD);
        registry.add("MCP_STORAGE_BACKEND", () -> "local");
        registry.add("MCP_STORAGE_LOCAL_ROOT", () -> STORAGE_ROOT.toString());
        registry.add("SNOWFLAKE_WORKER_ID", () -> "2");
        registry.add("MCP_LOG_LEVEL", () -> "INFO");
        registry.add("MCP_NEGOTIATED_VERSION_TTL", () -> "24h");
    }

    @BeforeEach
    void resetAuthData() {
        JdbcTemplate jdbc = jdbc();
        jdbc.update("DELETE FROM mcp_token_service_scope");
        jdbc.update("DELETE FROM mcp_client_token");
        jdbc.update("DELETE FROM mcp_service_tag");
        jdbc.update("DELETE FROM mcp_service_auth_param");
        jdbc.update("DELETE FROM mcp_tool");
        jdbc.update("DELETE FROM mcp_import_session");
        jdbc.update("DELETE FROM mcp_service");
        jdbc.update("DELETE FROM mcp_tag");
        jdbc.update("DELETE FROM mcp_user WHERE role <> 'ROOT'");
        jdbc.update("DELETE FROM mcp_tenant WHERE id <> 1");
        jdbc.update("DELETE FROM mcp_config");
        jdbc.update("DELETE FROM mcp_negotiated_version");
        jdbc.update("DELETE FROM mcp_session");
        jdbc.update("DELETE FROM mcp_operation_log");
        jdbc.update("DELETE FROM mcp_user_notification");
        jdbc.update("DELETE FROM mcp_agent_audit");
        jdbc.update("UPDATE mcp_tenant SET status = 'ACTIVE', expires_at = NULL WHERE id = 1");
        jdbc.update("UPDATE mcp_user SET username = 'root', display_name = 'root', role = 'ROOT',"
                        + " status = 'ACTIVE', password_hash = ?, must_change_password = FALSE,"
                        + " failed_attempts = 0, locked_until = NULL, auth_source = 'LOCAL'"
                        + " WHERE tenant_id = 1 AND role = 'ROOT'",
                rootHash());
        userStatusCache.invalidateTenant(1L);
        configService.invalidate(1L);
        if (mcpBundleManager != null) {
            // Direct table deletes bypass the production write hooks.
            mcpBundleManager.invalidate(0L);
        }
    }

    protected JdbcTemplate jdbc() {
        return new JdbcTemplate(dataSource);
    }

    protected long rootUserId() {
        Long id = jdbc().queryForObject(
                "SELECT id FROM mcp_user WHERE tenant_id = 1 AND role = 'ROOT' AND deleted_seq = 0",
                Long.class);
        return id == null ? 0L : id;
    }

    protected String rootHash() {
        String hash = rootHash;
        if (hash == null) {
            hash = passwordService.hash(ROOT_PASSWORD);
            rootHash = hash;
        }
        return hash;
    }

    protected record LoginOutcome(String token, JsonNode body, MockHttpServletResponse response) {
    }

    protected LoginOutcome login(String tenantCode, String username, String password) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(java.util.Map.of(
                                "tenantCode", tenantCode, "username", username, "password", password))))
                .andExpect(status().isOk())
                .andReturn();
        String token = cookieToken(result);
        return new LoginOutcome(token, JSON.readTree(result.getResponse().getContentAsString()),
                result.getResponse());
    }

    protected String loginToken(String tenantCode, String username, String password) throws Exception {
        return login(tenantCode, username, password).token();
    }

    protected static String cookieToken(MvcResult result) {
        for (String header : result.getResponse().getHeaders("Set-Cookie")) {
            if (header.startsWith("mcp_console_jwt=")) {
                int semicolon = header.indexOf(';');
                String pair = semicolon < 0 ? header : header.substring(0, semicolon);
                return pair.substring("mcp_console_jwt=".length());
            }
        }
        throw new AssertionError("Set-Cookie mcp_console_jwt missing: "
                + result.getResponse().getHeaders("Set-Cookie"));
    }

    protected static JsonNode body(MvcResult result) {
        try {
            return JSON.readTree(result.getResponse().getContentAsString());
        } catch (Exception ex) {
            throw new AssertionError("Response is not JSON: " + ex.getMessage(), ex);
        }
    }

    protected void clearMustChange(long userId, long tenantId) {
        jdbc().update("UPDATE mcp_user SET must_change_password = FALSE WHERE id = ?", userId);
        userStatusCache.invalidateAndBroadcast(userId, tenantId);
    }

    protected long userId(String username) {
        Long id = jdbc().queryForObject(
                "SELECT id FROM mcp_user WHERE username = ? AND deleted_seq = 0", Long.class, username);
        return id == null ? 0L : id;
    }

    /** JSON columns need an explicit text cast on PostgreSQL before LIKE. */
    protected static String detailExpr() {
        return "postgresql".equals(TEST_DIALECT) ? "CAST(detail_json AS TEXT)" : "detail_json";
    }

    private static String resolveDialect() {
        String raw = System.getenv("MCP_TEST_DB");
        if (raw == null || raw.isBlank()) {
            return "mysql";
        }
        String dialect = raw.trim().toLowerCase(java.util.Locale.ROOT);
        if (!dialect.equals("mysql") && !dialect.equals("postgresql")) {
            throw new IllegalArgumentException("MCP_TEST_DB must be mysql or postgresql, got: " + raw);
        }
        return dialect;
    }

    private static MySQLContainer<?> startMysql() {
        MySQLContainer<?> container = new MySQLContainer<>("mysql:8.0.36")
                .withDatabaseName("mcp_bridge")
                .withUsername("mcpbridge")
                .withPassword("test-password");
        container.start();
        return container;
    }

    private static PostgreSQLContainer<?> startPostgres() {
        PostgreSQLContainer<?> container = new PostgreSQLContainer<>("postgres:16")
                .withDatabaseName("mcp_bridge")
                .withUsername("mcpbridge")
                .withPassword("test-password");
        container.start();
        return container;
    }

    private static Path createStorageRoot() {
        try {
            return Files.createTempDirectory("mcp-jwt-it-");
        } catch (Exception ex) {
            throw new ExceptionInInitializerError(ex);
        }
    }

    private static String withUtc(String jdbcUrl) {
        return jdbcUrl + (jdbcUrl.contains("?") ? "&" : "?") + "connectionTimeZone=UTC";
    }

    private static void stopContainers() {
        try {
            if (MYSQL != null) {
                MYSQL.stop();
            }
            if (POSTGRES != null) {
                POSTGRES.stop();
            }
            REDIS.stop();
        } catch (RuntimeException ignored) {
            // Best-effort cleanup; Ryuk remains the backstop.
        }
    }
}
