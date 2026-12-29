package com.veronicadavichi.mcprestbridge.db;

import static org.assertj.core.api.Assertions.assertThat;

import com.veronicadavichi.mcprestbridge.config.DataSourceConfig;
import com.veronicadavichi.mcprestbridge.config.FlywayConfig;
import com.veronicadavichi.mcprestbridge.infra.service.CleanupBatchExecutor;
import com.veronicadavichi.mcprestbridge.infra.service.CleanupService;
import com.veronicadavichi.mcprestbridge.infra.context.TenantContext;
import com.veronicadavichi.mcprestbridge.support.TestEnv;
import com.zaxxer.hikari.HikariDataSource;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class CleanupContractTest {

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

    private static final Instant NOW = Instant.parse("2026-06-01T00:00:00Z");
    private static final List<Db> DATABASES = new ArrayList<>();
    private static HikariDataSource mysql;
    private static HikariDataSource postgres;

    record Db(String name, HikariDataSource dataSource, JdbcTemplate jdbc, CleanupService service) {
    }

    @BeforeAll
    static void setUp() throws Exception {
        Path storageRoot = Files.createTempDirectory("mcp-cleanup-test");
        String mysqlUrl = MYSQL.getJdbcUrl() + (MYSQL.getJdbcUrl().contains("?") ? "&" : "?")
                + "connectionTimeZone=UTC";
        mysql = new DataSourceConfig().dataSource(
                TestEnv.guard("mysql", mysqlUrl, MYSQL.getUsername(), MYSQL.getPassword(), storageRoot));
        postgres = new DataSourceConfig().dataSource(
                TestEnv.guard("postgresql", POSTGRES.getJdbcUrl(), POSTGRES.getUsername(),
                        POSTGRES.getPassword(), storageRoot));
        FlywayConfig.createFlyway(mysql, "mysql").migrate();
        FlywayConfig.createFlyway(postgres, "postgresql").migrate();
        for (HikariDataSource dataSource : List.of(mysql, postgres)) {
            DATABASES.add(new Db(
                    dataSource == mysql ? "mysql" : "postgresql",
                    dataSource,
                    new JdbcTemplate(dataSource),
                    new CleanupService(dataSource)));
        }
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
    void clearTables() {
        TenantContext.clear();
        for (Db db : DATABASES) {
            db.jdbc().update("DELETE FROM mcp_import_session");
            db.jdbc().update("DELETE FROM mcp_user_notification");
            db.jdbc().update("DELETE FROM mcp_operation_log");
        }
    }

    @Test
    void removesExpiredRowsForEveryTenantInBoundedBatchesAndKeepsUnexpiredRows() {
        for (Db db : DATABASES) {
            for (int i = 0; i < 501; i++) {
                insertImportSession(db.jdbc(), 10_000L + i, i % 2 == 0 ? 1L : 2L, NOW.minusSeconds(60));
            }
            insertImportSession(db.jdbc(), 20_001L, 1L, NOW.plusSeconds(60));
            insertImportSession(db.jdbc(), 20_002L, 2L, NOW.plusSeconds(60));

            CleanupBatchExecutor.Result imports = db.service().cleanupExpiredImportSessions(NOW);
            assertThat(imports.deleted()).as(db.name() + " expired import rows").isEqualTo(501);
            assertThat(imports.batches()).as(db.name() + " import batch count").isEqualTo(2);
            assertThat(db.jdbc().queryForList(
                    "SELECT id FROM mcp_import_session ORDER BY id", Long.class))
                    .containsExactly(20_001L, 20_002L);

            insertNotification(db.jdbc(), 30_001L, 1L, NOW.minusSeconds(60));
            insertNotification(db.jdbc(), 30_002L, 2L, NOW.minusSeconds(60));
            insertNotification(db.jdbc(), 30_003L, 1L, NOW.plusSeconds(60));
            insertNotification(db.jdbc(), 30_004L, 2L, NOW.plusSeconds(60));

            CleanupBatchExecutor.Result notifications = db.service().cleanupExpiredNotifications(NOW);
            assertThat(notifications.deleted()).as(db.name() + " expired notifications").isEqualTo(2);
            assertThat(db.jdbc().queryForList(
                    "SELECT id FROM mcp_user_notification ORDER BY id", Long.class))
                    .containsExactly(30_003L, 30_004L);

            insertOperationLog(db.jdbc(), 40_001L, 1L, NOW.minus(Duration.ofDays(181)));
            insertOperationLog(db.jdbc(), 40_002L, 2L, NOW.minus(Duration.ofDays(181)));
            insertOperationLog(db.jdbc(), 40_003L, 1L, NOW.minus(Duration.ofDays(179)));
            insertOperationLog(db.jdbc(), 40_004L, 2L, NOW.minus(Duration.ofDays(179)));

            CleanupBatchExecutor.Result logs = db.service().cleanupExpiredOperationLogs(NOW);
            assertThat(logs.deleted()).as(db.name() + " expired logs").isEqualTo(2);
            assertThat(db.jdbc().queryForList(
                    "SELECT id FROM mcp_operation_log ORDER BY id", Long.class))
                    .containsExactly(40_003L, 40_004L);
            assertThat(TenantContext.getTenantId()).isNull();
        }
    }

    @Test
    void cleansEveryTenantEvenWhenARequestTenantContextIsPresent() {
        for (Db db : DATABASES) {
            insertImportSession(db.jdbc(), 50_001L, 1L, NOW.minusSeconds(60));
            insertImportSession(db.jdbc(), 50_002L, 2L, NOW.minusSeconds(60));
            insertNotification(db.jdbc(), 50_011L, 1L, NOW.minusSeconds(60));
            insertNotification(db.jdbc(), 50_012L, 2L, NOW.minusSeconds(60));
            insertOperationLog(db.jdbc(), 50_021L, 1L, NOW.minus(Duration.ofDays(181)));
            insertOperationLog(db.jdbc(), 50_022L, 2L, NOW.minus(Duration.ofDays(181)));

            TenantContext.setTenantId(1L);
            try {
                assertThat(db.service().cleanupExpiredImportSessions(NOW).deleted()).isEqualTo(2);
                assertThat(db.service().cleanupExpiredNotifications(NOW).deleted()).isEqualTo(2);
                assertThat(db.service().cleanupExpiredOperationLogs(NOW).deleted()).isEqualTo(2);
            } finally {
                TenantContext.clear();
            }
            assertThat(db.jdbc().queryForObject("SELECT COUNT(*) FROM mcp_import_session", Integer.class))
                    .isZero();
            assertThat(db.jdbc().queryForObject(
                    "SELECT COUNT(*) FROM mcp_user_notification", Integer.class)).isZero();
            assertThat(db.jdbc().queryForObject("SELECT COUNT(*) FROM mcp_operation_log", Integer.class))
                    .isZero();
        }
    }

    private static void insertImportSession(JdbcTemplate jdbc, long id, long tenantId, Instant expiresAt) {
        Timestamp now = Timestamp.from(NOW);
        jdbc.update("""
                INSERT INTO mcp_import_session (
                    id, tenant_id, service_id, status, file_name, file_size, file_path,
                    item_total, warning_count, expires_at, created_at, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
                id, tenantId, 9001L, "PARSED", "import.yaml", 128L, "/tmp/import.yaml",
                0, 0, Timestamp.from(expiresAt), now, now);
    }

    private static void insertNotification(JdbcTemplate jdbc, long id, long tenantId, Instant expireAt) {
        Timestamp now = Timestamp.from(NOW);
        jdbc.update("""
                INSERT INTO mcp_user_notification (
                    id, tenant_id, user_id, type, title, expire_at, created_at, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?)""",
                id, tenantId, 8001L, "SYSTEM", "cleanup-test", Timestamp.from(expireAt), now, now);
    }

    private static void insertOperationLog(JdbcTemplate jdbc, long id, long tenantId, Instant createdAt) {
        jdbc.update("""
                INSERT INTO mcp_operation_log (
                    id, tenant_id, source, action, result, created_at
                ) VALUES (?, ?, ?, ?, ?, ?)""",
                id, tenantId, "CONSOLE", "TEST", "SUCCESS", Timestamp.from(createdAt));
    }
}
