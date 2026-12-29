package com.veronicadavichi.mcprestbridge.config;

import java.util.List;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * Fail-fast startup gate. Bean initialization happens before Tomcat starts
 * accepting requests; all configuration errors are collected in one attempt.
 */
@Component
public class StartupGuard implements InitializingBean {

    private static final Logger log = LoggerFactory.getLogger(StartupGuard.class);

    private final Environment environment;
    private final Set<String> environmentKeys;
    private EnvProperties properties;

    @Autowired
    public StartupGuard(Environment environment) {
        this(environment, System.getenv().keySet());
    }

    public StartupGuard(Environment environment, Set<String> environmentKeys) {
        this.environment = environment;
        this.environmentKeys = environmentKeys;
    }

    @Override
    public void afterPropertiesSet() {
        EnvProperties.LoadResult result = EnvProperties.load(environment, environmentKeys);
        if (!result.errors().isEmpty()) {
            throw new IllegalStateException(
                    "Invalid environment configuration:\n - " + String.join("\n - ", result.errors()));
        }
        this.properties = result.properties();
        logStartupSummary(properties);
    }

    public EnvProperties properties() {
        if (properties == null) {
            throw new IllegalStateException("StartupGuard has not completed validation");
        }
        return properties;
    }

    private static void logStartupSummary(EnvProperties p) {
        log.info(
                "Startup configuration: dbDialect={}, authMode={}, prodProfile={}, sessionStore={},"
                        + " storageBackend={}, workerId={}, serverPort={}, logLevel={},"
                        + " ssrfAllowedPorts={}, negotiatedVersionTtl={}, apifoxApiBaseUrl={},"
                        + " apifoxTimeoutMs={}, apifoxServerTokenConfigured={}",
                p.dbDialect(),
                p.authMode(),
                p.prodProfile(),
                p.sessionStore(),
                p.storageBackend(),
                p.snowflakeWorkerId(),
                p.serverPort(),
                p.logLevel(),
                p.ssrfAllowedPorts(),
                p.negotiatedVersionTtl(),
                p.apifoxApiBaseUrl(),
                p.apifoxTimeoutMs(),
                p.apifoxAccessToken() != null);
        if ("memory".equals(p.sessionStore())) {
            log.warn("MCP_SESSION_STORE=memory is only valid for a single instance; do not use with multiple replicas");
        }
    }

    /** Visible for tests that need to assert the collected error list without parsing the exception. */
    List<String> validationErrors() {
        return EnvProperties.load(environment, environmentKeys).errors();
    }
}
