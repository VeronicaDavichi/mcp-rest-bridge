package com.veronicadavichi.mcprestbridge.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.mock.env.MockEnvironment;

class StartupGuardTest {

    private static final String JWT_SECRET = "0123456789abcdef0123456789abcdef";
    private static final String DB_PASSWORD = "db-secret-value";
    private static final String REDIS_PASSWORD = "redis-secret-value";
    private static final String APIFOX_TOKEN = "apifox-secret-value";

    @TempDir
    Path storageRoot;

    @Test
    void acceptsValidConfigurationAndUsesDocumentedDefaults() {
        MockEnvironment environment = environment(validEnv());
        StartupGuard guard = new StartupGuard(environment, validEnv().keySet());

        assertThatCode(guard::afterPropertiesSet).doesNotThrowAnyException();

        EnvProperties p = guard.properties();
        assertThat(p.dbDialect()).isEqualTo("mysql");
        assertThat(p.dbPoolMax()).isEqualTo(20);
        assertThat(p.redisPort()).isEqualTo(6379);
        assertThat(p.redisDb()).isZero();
        assertThat(p.sessionStore()).isEqualTo("redis");
        assertThat(p.authMode()).isEqualTo("jwt");
        assertThat(p.storageBackend()).isEqualTo("local");
        assertThat(p.ssrfAllowedPorts()).containsExactly(80, 443);
        assertThat(p.serverPort()).isEqualTo(8080);
        assertThat(p.logLevel()).isEqualTo("INFO");
        assertThat(p.negotiatedVersionTtl()).isEqualTo(Duration.ofHours(24));
        assertThat(p.apifoxApiBaseUrl()).isEqualTo("https://api.apifox.com");
        assertThat(p.apifoxTimeoutMs()).isEqualTo(15000);
        assertThat(p.apifoxAccessToken()).isEqualTo(APIFOX_TOKEN);
        assertThat(p.toString()).doesNotContain(JWT_SECRET, DB_PASSWORD, REDIS_PASSWORD, APIFOX_TOKEN);
    }

    @Test
    void reportsAllMissingRequiredKeysAtOnceWithoutSecretValues() {
        Map<String, String> env = validEnv();
        env.remove("MCP_DB_DIALECT");
        env.remove("MCP_DB_URL");
        env.remove("MCP_DB_USERNAME");
        env.remove("MCP_DB_PASSWORD");
        env.remove("MCP_REDIS_HOST");
        env.remove("SNOWFLAKE_WORKER_ID");
        env.remove("MCP_JWT_SECRET");
        env.remove("MCP_STORAGE_LOCAL_ROOT");

        StartupGuard guard = new StartupGuard(environment(env), env.keySet());

        assertThatThrownBy(guard::afterPropertiesSet)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("MCP_DB_DIALECT is required")
                .hasMessageContaining("MCP_DB_URL is required")
                .hasMessageContaining("MCP_DB_USERNAME is required")
                .hasMessageContaining("MCP_DB_PASSWORD is required")
                .hasMessageContaining("MCP_REDIS_HOST is required")
                .hasMessageContaining("SNOWFLAKE_WORKER_ID is required")
                .hasMessageContaining("MCP_JWT_SECRET is required")
                .hasMessageContaining("MCP_STORAGE_LOCAL_ROOT is required");
    }

    @Test
    void rejectsUnknownMcpKeyButAllowsReservedAndTestKeys() {
        Map<String, String> env = validEnv();
        env.put("MCP_TYPO_KEY", "x");
        env.put("MCP_S3_ENDPOINT", "http://minio:9000");
        env.put("MCP_S3_PATH_STYLE", "true");
        env.put("MCP_TEST_DB", "mysql");

        StartupGuard guard = new StartupGuard(environment(env), env.keySet());

        assertThatThrownBy(guard::afterPropertiesSet)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Unknown MCP_* environment variable: MCP_TYPO_KEY")
                .hasMessageNotContaining("MCP_S3_ENDPOINT")
                .hasMessageNotContaining("MCP_TEST_DB");
    }

    @Test
    void rejectsProdWithDevAuthMode() {
        Map<String, String> env = validEnv();
        env.put("SPRING_PROFILES_ACTIVE", "prod,cloud");
        env.put("MCP_AUTH_MODE", "dev");

        StartupGuard guard = new StartupGuard(environment(env), env.keySet());

        assertThatThrownBy(guard::afterPropertiesSet)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("MCP_AUTH_MODE=dev is forbidden when SPRING_PROFILES_ACTIVE includes prod");
    }

    @Test
    void rejectsS3StorageAndMissingUtcOnMysql() {
        Map<String, String> env = validEnv();
        env.put("MCP_STORAGE_BACKEND", "s3");
        env.put("MCP_DB_URL", "jdbc:mysql://localhost:3306/mcp_bridge");

        StartupGuard guard = new StartupGuard(environment(env), env.keySet());

        assertThatThrownBy(guard::afterPropertiesSet)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("MCP_STORAGE_BACKEND must be 'local'")
                .hasMessageContaining("MCP_DB_URL must contain connectionTimeZone=UTC");
    }

    @Test
    void rejectsOutOfRangeAndMalformedValues() {
        Map<String, String> env = validEnv();
        env.put("MCP_DB_POOL_MAX", "101");
        env.put("MCP_REDIS_PORT", "0");
        env.put("MCP_REDIS_DB", "16");
        env.put("SNOWFLAKE_WORKER_ID", "32");
        env.put("MCP_SESSION_STORE", "file");
        env.put("MCP_AUTH_MODE", "basic");
        env.put("MCP_LOG_LEVEL", "TRACE");
        env.put("MCP_NEGOTIATED_VERSION_TTL", "tomorrow");
        env.put("SSRF_ALLOWED_PORTS", "80,70000,abc");
        env.put("MCP_JWT_SECRET", "too-short-secret");
        env.put("MCP_APIFOX_API_BASE_URL", "ftp://apifox.example");
        env.put("MCP_APIFOX_TIMEOUT_MS", "100");

        StartupGuard guard = new StartupGuard(environment(env), env.keySet());
        var errors = guard.validationErrors();

        assertThat(errors).anyMatch(e -> e.contains("MCP_DB_POOL_MAX"));
        assertThat(errors).anyMatch(e -> e.contains("MCP_REDIS_PORT"));
        assertThat(errors).anyMatch(e -> e.contains("MCP_REDIS_DB"));
        assertThat(errors).anyMatch(e -> e.contains("SNOWFLAKE_WORKER_ID"));
        assertThat(errors).anyMatch(e -> e.contains("MCP_SESSION_STORE"));
        assertThat(errors).anyMatch(e -> e.contains("MCP_AUTH_MODE"));
        assertThat(errors).anyMatch(e -> e.contains("MCP_LOG_LEVEL"));
        assertThat(errors).anyMatch(e -> e.contains("MCP_NEGOTIATED_VERSION_TTL"));
        assertThat(errors).filteredOn(e -> e.contains("SSRF_ALLOWED_PORTS")).hasSize(2);
        assertThat(errors).anyMatch(e -> e.contains("MCP_JWT_SECRET"));
        assertThat(errors).anyMatch(e -> e.contains("MCP_APIFOX_API_BASE_URL"));
        assertThat(errors).anyMatch(e -> e.contains("MCP_APIFOX_TIMEOUT_MS"));
        assertThat(errors).allMatch(e -> !e.contains("too-short-secret"));
    }

    @Test
    void acceptsPrivateApifoxBaseUrlAndNormalizesTrailingSlash() {
        Map<String, String> env = validEnv();
        env.put("MCP_APIFOX_API_BASE_URL", "https://apifox.internal.example/prefix///");
        env.put("MCP_APIFOX_TIMEOUT_MS", "3000");

        StartupGuard guard = new StartupGuard(environment(env), env.keySet());

        assertThatCode(guard::afterPropertiesSet).doesNotThrowAnyException();
        assertThat(guard.properties().apifoxApiBaseUrl())
                .isEqualTo("https://apifox.internal.example/prefix");
        assertThat(guard.properties().apifoxTimeoutMs()).isEqualTo(3000);
    }

    @Test
    void rejectsApifoxBaseUrlWithUserInfoOrQuery() {
        Map<String, String> env = validEnv();
        env.put("MCP_APIFOX_API_BASE_URL", "https://user:pass@apifox.example/?x=1");

        StartupGuard guard = new StartupGuard(environment(env), env.keySet());

        assertThat(guard.validationErrors())
                .anyMatch(e -> e.contains("MCP_APIFOX_API_BASE_URL"));
    }

    @Test
    void acceptsPostgresqlWithoutMysqlUtcSuffix() {
        Map<String, String> env = validEnv();
        env.put("MCP_DB_DIALECT", "postgresql");
        env.put("MCP_DB_URL", "jdbc:postgresql://localhost:5432/mcp_bridge");

        assertThatCode(() -> new StartupGuard(environment(env), env.keySet()).afterPropertiesSet())
                .doesNotThrowAnyException();
    }

    @Test
    void canSwitchToMemorySessionStore() {
        Map<String, String> env = validEnv();
        env.put("MCP_SESSION_STORE", "memory");

        StartupGuard guard = new StartupGuard(environment(env), env.keySet());
        assertThatCode(guard::afterPropertiesSet).doesNotThrowAnyException();
        assertThat(guard.properties().sessionStore()).isEqualTo("memory");
    }

    @Test
    void startsInASpringContextAndLogsNoSecrets() {
        MockEnvironment environment = environment(validEnv());
        Logger logger = (Logger) LoggerFactory.getLogger(StartupGuard.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
                context.setEnvironment(environment);
                context.register(StartupGuard.class);
                context.refresh();
                assertThat(context.getBean(StartupGuard.class).properties().dbDialect()).isEqualTo("mysql");
            }
            String logs = appender.list.stream()
                    .map(ILoggingEvent::getFormattedMessage)
                    .collect(Collectors.joining("\n"));
            assertThat(logs)
                    .contains("Startup configuration")
                    .doesNotContain(JWT_SECRET, DB_PASSWORD, REDIS_PASSWORD, APIFOX_TOKEN);
        } finally {
            logger.detachAppender(appender);
        }
    }

    private Map<String, String> validEnv() {
        Map<String, String> env = new LinkedHashMap<>();
        env.put("MCP_DB_DIALECT", "mysql");
        env.put("MCP_DB_URL", "jdbc:mysql://localhost:3306/mcp_bridge?connectionTimeZone=UTC");
        env.put("MCP_DB_USERNAME", "mcpbridge");
        env.put("MCP_DB_PASSWORD", DB_PASSWORD);
        env.put("MCP_REDIS_HOST", "localhost");
        env.put("MCP_REDIS_PASSWORD", REDIS_PASSWORD);
        env.put("SNOWFLAKE_WORKER_ID", "1");
        env.put("MCP_JWT_SECRET", JWT_SECRET);
        env.put("MCP_STORAGE_LOCAL_ROOT", storageRoot.toString());
        env.put("MCP_APIFOX_ACCESS_TOKEN", APIFOX_TOKEN);
        env.put("MCP_TEST_DB", "mysql");
        return env;
    }

    private static MockEnvironment environment(Map<String, String> values) {
        MockEnvironment environment = new MockEnvironment();
        values.forEach(environment::setProperty);
        return environment;
    }
}
