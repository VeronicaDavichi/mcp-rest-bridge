package com.veronicadavichi.mcprestbridge.db;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.veronicadavichi.mcprestbridge.config.DataSourceConfig;
import com.veronicadavichi.mcprestbridge.config.FlywayConfig;
import com.veronicadavichi.mcprestbridge.config.MybatisPlusConfig;
import com.veronicadavichi.mcprestbridge.infra.service.AuditBatchWriter;
import com.veronicadavichi.mcprestbridge.infra.util.AuditDetails;
import com.veronicadavichi.mcprestbridge.infra.dto.AuditEvent;
import com.veronicadavichi.mcprestbridge.infra.mapper.AuditLogMapper;
import com.veronicadavichi.mcprestbridge.infra.service.AuditService;
import com.veronicadavichi.mcprestbridge.infra.util.ClockGuard;
import com.veronicadavichi.mcprestbridge.infra.service.SnowflakeIdGenerator;
import com.veronicadavichi.mcprestbridge.support.TestEnv;
import com.zaxxer.hikari.HikariDataSource;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class AuditContractTest {

    @Container
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.0.36")
            .withDatabaseName("mcp_bridge")
            .withUsername("mcpbridge")
            .withPassword("test-password");

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16")
            .withDatabaseName("mcp_bridge")
            .withUsername("mcpbridge")
            .withPassword("test-password");

    private static final List<Db> DATABASES = new ArrayList<>();
    private static HikariDataSource mysql;
    private static HikariDataSource postgres;
    private static final SnowflakeIdGenerator IDS =
            new SnowflakeIdGenerator(new ClockGuard(Clock.systemUTC()), 1);

    record Db(String name, HikariDataSource dataSource, AuditLogMapper mapper) {
    }

    @BeforeAll
    static void setUp() throws Exception {
        Path storageRoot = Files.createTempDirectory("mcp-audit-test");
        String mysqlUrl = MYSQL.getJdbcUrl() + (MYSQL.getJdbcUrl().contains("?") ? "&" : "?")
                + "connectionTimeZone=UTC";
        mysql = new DataSourceConfig().dataSource(
                TestEnv.guard("mysql", mysqlUrl, MYSQL.getUsername(), MYSQL.getPassword(), storageRoot));
        postgres = new DataSourceConfig().dataSource(
                TestEnv.guard("postgresql", POSTGRES.getJdbcUrl(), POSTGRES.getUsername(),
                        POSTGRES.getPassword(), storageRoot));
        FlywayConfig.createFlyway(mysql, "mysql").migrate();
        FlywayConfig.createFlyway(postgres, "postgresql").migrate();
        DATABASES.add(new Db("mysql", mysql, mapperFor(mysql)));
        DATABASES.add(new Db("postgresql", postgres, mapperFor(postgres)));
    }

    @AfterAll
    static void tearDown() {
        if (mysql != null) {
            mysql.close();
        }
        if (postgres != null) {
            postgres.close();
        }
    }

    @BeforeEach
    void clearTables() throws Exception {
        for (Db db : DATABASES) {
            try (Connection connection = db.dataSource().getConnection();
                    Statement statement = connection.createStatement()) {
                statement.executeUpdate("DELETE FROM mcp_operation_log");
                statement.executeUpdate("DELETE FROM mcp_service");
            }
        }
    }

    @Test
    void consoleAuditJoinsBusinessTransactionAndRollsBackTogether() throws Exception {
        for (Db db : DATABASES) {
            AuditService audit = new AuditService(db.mapper(), IDS);
            JdbcTemplate jdbc = new JdbcTemplate(db.dataSource());
            TransactionTemplate transaction = new TransactionTemplate(
                    new DataSourceTransactionManager(db.dataSource()));

            assertThatThrownBy(() -> transaction.executeWithoutResult(status -> {
                insertService(jdbc, 9001L, 1L, "rollback-svc");
                audit.record(AuditEvent.builder(1L, "CONSOLE", "SERVICE_CREATE")
                        .userId(10L).userName("admin")
                        .targetType("SERVICE").targetId(9001L).targetName("rollback-svc")
                        .requestId("trace-rollback").method("POST /api/v1/services")
                        .detail(Map.of("name", "rollback-svc", "id", 9001L))
                        .build());
                throw new IllegalStateException("force rollback");
            })).isInstanceOf(IllegalStateException.class);

            assertThat(count(db, "mcp_service")).isZero();
            assertThat(count(db, "mcp_operation_log")).isZero();
        }
    }

    @Test
    void consoleAuditPersistsAllowedDetailAndDropsSensitiveInput() throws Exception {
        for (Db db : DATABASES) {
            AuditService audit = new AuditService(db.mapper(), IDS);
            JdbcTemplate jdbc = new JdbcTemplate(db.dataSource());
            TransactionTemplate transaction = new TransactionTemplate(
                    new DataSourceTransactionManager(db.dataSource()));

            transaction.executeWithoutResult(status -> {
                insertService(jdbc, 9002L, 1L, "committed-svc");
                audit.record(AuditEvent.builder(1L, "CONSOLE", "SERVICE_CREATE")
                        .userId(10L).userName("admin")
                        .targetType("SERVICE").targetId(9002L).targetName("committed-svc")
                        .requestId("trace-commit").method("POST /api/v1/services")
                        .result("SUCCESS")
                        .detail(Map.of(
                                "name", "committed-svc",
                                "id", 9002L,
                                "password", "p@ss",
                                "arguments", "secret-arg",
                                "headers", "Authorization: Bearer secret-token",
                                "httpStatus", 200,
                                "isError", false))
                        .build());
            });

            try (Connection connection = db.dataSource().getConnection();
                    Statement statement = connection.createStatement();
                    ResultSet rs = statement.executeQuery("""
                            SELECT source, action, user_id, target_type, target_id, request_id,
                                   result, detail_json, created_at
                            FROM mcp_operation_log""")) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getString("source")).isEqualTo("CONSOLE");
                assertThat(rs.getString("action")).isEqualTo("SERVICE_CREATE");
                assertThat(rs.getLong("user_id")).isEqualTo(10L);
                assertThat(rs.getString("target_type")).isEqualTo("SERVICE");
                assertThat(rs.getLong("target_id")).isEqualTo(9002L);
                assertThat(rs.getString("request_id")).isEqualTo("trace-commit");
                assertThat(rs.getString("result")).isEqualTo("SUCCESS");
                assertThat(rs.getTimestamp("created_at")).isNotNull();
                String detail = rs.getString("detail_json");
                assertThat(detail).contains("committed-svc", "httpStatus", "isError");
                assertThat(detail).doesNotContain("p@ss", "secret-arg", "secret-token", "headers", "arguments");
                assertThat(rs.next()).isFalse();
            }
        }
    }

    @Test
    void mcpAuditIsWrittenAsynchronouslyWithExplicitTenantIds() throws Exception {
        for (Db db : DATABASES) {
            AuditBatchWriter writer = new AuditBatchWriter(db.mapper(), IDS);
            writer.afterPropertiesSet();
            try {
                writer.submit(AuditEvent.builder(1L, "MCP", "TOOLS_CALL")
                        .tokenId(71L).tokenName("key-1")
                        .targetType("TOOL").targetId(81L).targetName("echo")
                        .serviceId(91L).toolId(81L)
                        .requestId("trace-mcp-1").method("tools/call")
                        .result("SUCCESS").durationMs(12)
                        .clientIp("127.0.0.1").userAgent("test-agent")
                        .detail(Map.of("httpStatus", 200, "isError", false,
                                "arguments", "secret-arg", "headers", "Authorization: Bearer secret-token"))
                        .build());
                writer.submit(AuditEvent.builder(2L, "MCP", "TOOLS_CALL")
                        .tokenId(72L).tokenName("key-2")
                        .targetType("TOOL").targetId(82L).targetName("fail")
                        .requestId("trace-mcp-2").method("tools/call")
                        .result("FAIL").durationMs(25)
                        .detail(Map.of("httpStatus", 502, "isError", true))
                        .build());

                waitUntil(() -> count(db, "mcp_operation_log") == 2, 3000);

                try (Connection connection = db.dataSource().getConnection();
                        Statement statement = connection.createStatement();
                        ResultSet rs = statement.executeQuery("""
                                SELECT tenant_id, source, action, token_id, token_name,
                                       target_type, target_id, target_name, request_id,
                                       method, result, duration_ms, detail_json
                                FROM mcp_operation_log ORDER BY tenant_id""")) {
                    assertThat(rs.next()).isTrue();
                    assertThat(rs.getLong("tenant_id")).isEqualTo(1L);
                    assertThat(rs.getString("source")).isEqualTo("MCP");
                    assertThat(rs.getString("action")).isEqualTo("TOOLS_CALL");
                    assertThat(rs.getLong("token_id")).isEqualTo(71L);
                    assertThat(rs.getString("token_name")).isEqualTo("key-1");
                    assertThat(rs.getString("target_type")).isEqualTo("TOOL");
                    assertThat(rs.getLong("target_id")).isEqualTo(81L);
                    assertThat(rs.getString("target_name")).isEqualTo("echo");
                    assertThat(rs.getString("request_id")).isEqualTo("trace-mcp-1");
                    assertThat(rs.getString("method")).isEqualTo("tools/call");
                    assertThat(rs.getString("result")).isEqualTo("SUCCESS");
                    assertThat(rs.getInt("duration_ms")).isEqualTo(12);
                    String detail = rs.getString("detail_json");
                    assertThat(detail).contains("httpStatus", "isError");
                    assertThat(detail).doesNotContain("secret-arg", "secret-token", "arguments", "headers");

                    assertThat(rs.next()).isTrue();
                    assertThat(rs.getLong("tenant_id")).isEqualTo(2L);
                    assertThat(rs.getString("request_id")).isEqualTo("trace-mcp-2");
                    assertThat(rs.getString("result")).isEqualTo("FAIL");
                    assertThat(rs.next()).isFalse();
                }
            } finally {
                writer.destroy();
            }
        }
    }

    @Test
    void detailWhitelistKeepsOnlySafeScalarKeysAndSanitizesValues() {
        String json = AuditDetails.toJson(Map.of(
                "name", "svc",
                "id", 7L,
                "password", "p@ss",
                "value", "raw-secret",
                "headers", "Authorization: Bearer x",
                "keys", List.of("a", "b"),
                "nameWithToken", "ignore"));
        assertThat(json).contains("\"name\":\"svc\"").contains("\"id\":7").contains("\"keys\":[\"a\",\"b\"]");
        assertThat(json).doesNotContain("p@ss", "raw-secret", "Authorization", "nameWithToken", "password");
        assertThat(AuditDetails.toJson(Map.of("password", "p@ss"))).isNull();
    }

    private static AuditLogMapper mapperFor(HikariDataSource dataSource) throws Exception {
        SqlSessionFactoryBean factoryBean = new SqlSessionFactoryBean();
        factoryBean.setDataSource(dataSource);
        factoryBean.setMapperLocations(
                new PathMatchingResourcePatternResolver().getResources("classpath*:mapper/**/*.xml"));
        factoryBean.setDatabaseIdProvider(new MybatisPlusConfig().databaseIdProvider());
        factoryBean.afterPropertiesSet();
        SqlSessionFactory factory = factoryBean.getObject();
        if (!factory.getConfiguration().hasMapper(AuditLogMapper.class)) {
            factory.getConfiguration().addMapper(AuditLogMapper.class);
        }
        return new SqlSessionTemplate(factory).getMapper(AuditLogMapper.class);
    }

    private static void insertService(JdbcTemplate jdbc, long id, long tenantId, String name) {
        Timestamp now = Timestamp.from(Instant.now());
        jdbc.update("""
                INSERT INTO mcp_service (
                    id, tenant_id, name, name_norm, short_name, url_prefix, enabled,
                    created_at, updated_at, version, deleted_seq
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
                id, tenantId, name, name, "aud", "http://example.test", true,
                now, now, 0, 0);
    }

    private static int count(Db db, String table) {
        try (Connection connection = db.dataSource().getConnection();
                Statement statement = connection.createStatement();
                ResultSet rs = statement.executeQuery("SELECT COUNT(*) FROM " + table)) {
            assertThat(rs.next()).isTrue();
            return rs.getInt(1);
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static void waitUntil(java.util.function.BooleanSupplier condition, long timeoutMillis)
            throws InterruptedException {
        long deadline = System.nanoTime() + timeoutMillis * 1_000_000L;
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(50);
        }
        assertThat(condition.getAsBoolean()).isTrue();
    }
}
