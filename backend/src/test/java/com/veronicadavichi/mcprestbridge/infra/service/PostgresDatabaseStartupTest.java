package com.veronicadavichi.mcprestbridge.infra.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.veronicadavichi.mcprestbridge.config.DataSourceConfig;
import com.veronicadavichi.mcprestbridge.config.StartupGuard;
import com.veronicadavichi.mcprestbridge.support.TestEnv;
import com.zaxxer.hikari.HikariDataSource;
import java.nio.file.Path;
import java.sql.Connection;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class PostgresDatabaseStartupTest {

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16")
            .withDatabaseName("mcp_bridge")
            .withUsername("mcpbridge")
            .withPassword("test-password");

    @TempDir
    Path storageRoot;

    private HikariDataSource dataSource;

    @BeforeEach
    void setUp() {
        StartupGuard guard = TestEnv.guard(
                "postgresql", POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword(), storageRoot);
        dataSource = new DataSourceConfig().dataSource(guard);
    }

    @AfterEach
    void tearDown() {
        if (dataSource != null) {
            dataSource.close();
        }
    }

    @Test
    void configuresReadCommittedOnPostgres() throws Exception {
        new DatabaseStartupValidator(dataSource, TestEnv.guard(
                "postgresql", POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword(), storageRoot))
                .afterPropertiesSet();

        try (Connection connection = dataSource.getConnection()) {
            assertThat(connection.getTransactionIsolation()).isEqualTo(Connection.TRANSACTION_READ_COMMITTED);
        }
    }
}
