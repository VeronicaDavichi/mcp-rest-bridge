package com.veronicadavichi.mcprestbridge.config;

import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Flyway is configured explicitly instead of through ambient properties so the
 * dialect directory and safety flags cannot drift from the startup gate.
 */
@Configuration
public class FlywayConfig {

    private static final Logger log = LoggerFactory.getLogger(FlywayConfig.class);

    @Bean(initMethod = "migrate")
    public Flyway flyway(DataSource dataSource, StartupGuard startupGuard) {
        return createFlyway(dataSource, startupGuard.properties().dbDialect());
    }

    public static Flyway createFlyway(DataSource dataSource, String dialect) {
        return Flyway.configure()
                .dataSource(dataSource)
                .locations("classpath:db/migration/" + dialect)
                .validateOnMigrate(true)
                .cleanDisabled(true)
                .baselineOnMigrate(false)
                .load();
    }

    /** 012 O10: after migrate, log only the effective schema version (no connection/credential data). */
    @Bean
    public ApplicationRunner migrationVersionLogger(Flyway flyway) {
        return args -> {
            MigrationInfo current = flyway.info().current();
            log.info("Database migration version: {}", current == null ? "none" : current.getVersion());
        };
    }
}
