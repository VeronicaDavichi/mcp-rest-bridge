package com.veronicadavichi.mcprestbridge.infra.service;

import com.veronicadavichi.mcprestbridge.config.EnvProperties;
import com.veronicadavichi.mcprestbridge.config.StartupGuard;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.stereotype.Component;

/**
 * Startup assertions for transaction isolation and MySQL strict mode. These
 * are database session facts, so they are checked by opening a real connection
 * instead of trusting the configuration file.
 */
@Component
public class DatabaseStartupValidator implements InitializingBean {

    private static final Logger log = LoggerFactory.getLogger(DatabaseStartupValidator.class);

    private final DataSource dataSource;
    private final StartupGuard startupGuard;

    public DatabaseStartupValidator(DataSource dataSource, StartupGuard startupGuard) {
        this.dataSource = dataSource;
        this.startupGuard = startupGuard;
    }

    @Override
    public void afterPropertiesSet() {
        EnvProperties p = startupGuard.properties();
        List<String> problems = new ArrayList<>();
        try (Connection connection = dataSource.getConnection()) {
            if (connection.getTransactionIsolation() != Connection.TRANSACTION_READ_COMMITTED) {
                problems.add("transaction isolation must be READ_COMMITTED, got level "
                        + connection.getTransactionIsolation());
            }
            if ("mysql".equals(p.dbDialect())) {
                checkMySqlStrictMode(connection, problems);
            }
        } catch (SQLException ex) {
            throw new IllegalStateException("Database startup validation failed: unable to query database", ex);
        }
        if (!problems.isEmpty()) {
            throw new IllegalStateException("Database startup validation failed: " + String.join("; ", problems));
        }
        log.info("Database startup validation passed: dialect={}, isolation=READ_COMMITTED", p.dbDialect());
    }

    private static void checkMySqlStrictMode(Connection connection, List<String> problems) throws SQLException {
        try (Statement statement = connection.createStatement();
                ResultSet resultSet = statement.executeQuery("SELECT @@sql_mode")) {
            if (!resultSet.next()) {
                problems.add("unable to read MySQL @@sql_mode");
                return;
            }
            String sqlMode = resultSet.getString(1);
            if (sqlMode == null || !sqlMode.contains("STRICT_ALL_TABLES")) {
                problems.add("MySQL @@sql_mode must include STRICT_ALL_TABLES");
            }
        }
    }
}
