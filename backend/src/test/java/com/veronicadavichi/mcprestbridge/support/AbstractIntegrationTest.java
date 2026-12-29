package com.veronicadavichi.mcprestbridge.support;

import io.restassured.RestAssured;
import io.restassured.http.ContentType;
import io.restassured.specification.RequestSpecification;
import com.veronicadavichi.mcprestbridge.mcp.runtime.McpBundleManager;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.BeforeAll;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * Full-stack test fixture. Set MCP_TEST_DB=mysql|postgresql (default mysql) to
 * select the database; each JVM starts its containers once and shares them
 * across all subclasses. Redis is always started because worker leasing and
 * configuration-cache invalidation are part of every boot.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
public abstract class AbstractIntegrationTest {

    protected static final String TEST_DIALECT = resolveDialect();
    private static final MySQLContainer<?> MYSQL = "mysql".equals(TEST_DIALECT) ? startMysql() : null;
    private static final PostgreSQLContainer<?> POSTGRES =
            "postgresql".equals(TEST_DIALECT) ? startPostgres() : null;
    private static final GenericContainer<?> REDIS =
            new GenericContainer<>("redis:7.4-alpine").withExposedPorts(6379);
    private static final Path STORAGE_ROOT = createStorageRoot();
    protected static final MockApifoxServer APIFOX = MockApifoxServer.start();

    static {
        REDIS.start();
        Runtime.getRuntime().addShutdownHook(new Thread(AbstractIntegrationTest::stopContainers));
    }

    @LocalServerPort
    protected int port;

    @Autowired
    protected MockMvc mockMvc;

    @Autowired
    protected DataSource dataSource;

    @Autowired(required = false)
    private McpBundleManager mcpBundleManager;

    /**
     * Tests clean the MCP tables with direct JDBC deletes, which bypass the
     * production write hooks; drop cached bundles before every test so a
     * previous test's snapshot cannot leak into the next one.
     */
    @BeforeEach
    void resetMcpBundleCache() {
        if (mcpBundleManager != null) {
            mcpBundleManager.invalidate(0L);
        }
    }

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
        // 004 uses the documented dev fixed principal; 009 overrides this to jwt
        // for full-context auth tests via -Dmcp.test.authMode=jwt.
        registry.add("MCP_AUTH_MODE", () -> System.getProperty("mcp.test.authMode", "dev"));
        registry.add("MCP_JWT_SECRET", () -> TestEnv.JWT_SECRET);
        registry.add("MCP_STORAGE_BACKEND", () -> "local");
        registry.add("MCP_STORAGE_LOCAL_ROOT", () -> STORAGE_ROOT.toString());
        registry.add("SNOWFLAKE_WORKER_ID", () -> "1");
        registry.add("MCP_LOG_LEVEL", () -> "INFO");
        registry.add("MCP_NEGOTIATED_VERSION_TTL", () -> "24h");
        registry.add("MCP_APIFOX_API_BASE_URL", APIFOX::baseUrl);
        registry.add("MCP_APIFOX_ACCESS_TOKEN", () -> "");
    }

    @BeforeAll
    static void logSelectedDatabase() {
        // Container selection is process-wide; keep it visible in CI logs.
        System.out.println("AbstractIntegrationTest dialect=" + TEST_DIALECT);
    }

    protected JdbcTemplate jdbc() {
        return new JdbcTemplate(dataSource);
    }

    /** Real-HTTP client bound to the random Tomcat port. */
    protected RequestSpecification http() {
        return RestAssured.given()
                .baseUri("http://localhost")
                .port(port)
                .accept(ContentType.JSON)
                .contentType(ContentType.JSON);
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
            return Files.createTempDirectory("mcp-integration-");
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
            APIFOX.stop();
        } catch (RuntimeException ignored) {
            // Best-effort cleanup; Ryuk remains the backstop.
        }
    }
}
