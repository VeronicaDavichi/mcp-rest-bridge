package com.veronicadavichi.mcprestbridge.config;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class DataSourceConfig {

    public static final String MYSQL_INIT_SQL =
            "SET SESSION sql_mode='STRICT_ALL_TABLES,NO_ENGINE_SUBSTITUTION,ONLY_FULL_GROUP_BY'";

    @Bean(destroyMethod = "close")
    public HikariDataSource dataSource(StartupGuard startupGuard) {
        EnvProperties p = startupGuard.properties();
        HikariConfig config = new HikariConfig();
        config.setPoolName("mcpbridge");
        config.setJdbcUrl(p.dbUrl());
        config.setUsername(p.dbUsername());
        config.setPassword(p.dbPassword());
        config.setMaximumPoolSize(p.dbPoolMax());
        config.setAutoCommit(true);
        config.setTransactionIsolation("TRANSACTION_READ_COMMITTED");
        if ("mysql".equals(p.dbDialect())) {
            config.setConnectionInitSql(MYSQL_INIT_SQL);
        }
        return new HikariDataSource(config);
    }
}
