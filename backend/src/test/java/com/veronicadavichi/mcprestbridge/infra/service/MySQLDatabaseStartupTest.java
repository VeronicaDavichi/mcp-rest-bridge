package com.veronicadavichi.mcprestbridge.infra.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.veronicadavichi.mcprestbridge.config.DataSourceConfig;
import com.veronicadavichi.mcprestbridge.config.StartupGuard;
import com.veronicadavichi.mcprestbridge.support.TestEnv;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class MySQLDatabaseStartupTest {

    @Container
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.0.36")
            .withDatabaseName("mcp_bridge")
            .withUsername("mcpbridge")
            .withPassword("test-password");

    @TempDir
    Path storageRoot;

    private StartupGuard guard;
    private HikariDataSource dataSource;

    @BeforeEach
    void setUp() {
        String url = MYSQL.getJdbcUrl() + (MYSQL.getJdbcUrl().contains("?") ? "&" : "?") + "connectionTimeZone=UTC";
        guard = TestEnv.guard("mysql", url, MYSQL.getUsername(), MYSQL.getPassword(), storageRoot);
        dataSource = new DataSourceConfig().dataSource(guard);
    }

    @AfterEach
    void tearDown() {
        if (dataSource != null) {
            dataSource.close();
        }
    }

    @Test
    void configuresReadCommittedAndStrictSqlMode() throws Exception {
        new DatabaseStartupValidator(dataSource, guard).afterPropertiesSet();

        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement()) {
            try (ResultSet rs = statement.executeQuery("SELECT @@transaction_isolation")) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getString(1)).isEqualTo("READ-COMMITTED");
            }
            try (ResultSet rs = statement.executeQuery("SELECT @@sql_mode")) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getString(1))
                        .contains("STRICT_ALL_TABLES")
                        .contains("NO_ENGINE_SUBSTITUTION")
                        .contains("ONLY_FULL_GROUP_BY");
            }
        }
    }

    @Test
    void validatorRejectsWrongIsolation() {
        HikariConfig config = hikariConfig();
        config.setTransactionIsolation("TRANSACTION_READ_UNCOMMITTED");
        config.setConnectionInitSql(DataSourceConfig.MYSQL_INIT_SQL);
        try (HikariDataSource wrongIsolation = new HikariDataSource(config)) {
            DatabaseStartupValidator validator = new DatabaseStartupValidator(wrongIsolation, guard);
            assertThatThrownBy(validator::afterPropertiesSet)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("transaction isolation must be READ_COMMITTED");
        }
    }

    @Test
    void validatorRejectsMissingStrictMode() {
        HikariConfig config = hikariConfig();
        config.setTransactionIsolation("TRANSACTION_READ_COMMITTED");
        config.setConnectionInitSql("SET SESSION sql_mode='NO_ENGINE_SUBSTITUTION'");
        try (HikariDataSource laxMode = new HikariDataSource(config)) {
            DatabaseStartupValidator validator = new DatabaseStartupValidator(laxMode, guard);
            assertThatThrownBy(validator::afterPropertiesSet)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("MySQL @@sql_mode must include STRICT_ALL_TABLES");
        }
    }

    private HikariConfig hikariConfig() {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(MYSQL.getJdbcUrl() + (MYSQL.getJdbcUrl().contains("?") ? "&" : "?") + "connectionTimeZone=UTC");
        config.setUsername(MYSQL.getUsername());
        config.setPassword(MYSQL.getPassword());
        return config;
    }
}
