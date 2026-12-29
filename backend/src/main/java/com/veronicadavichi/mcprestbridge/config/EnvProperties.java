package com.veronicadavichi.mcprestbridge.config;

import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.core.env.Environment;

/**
 * Typed, validated view of the environment-only configuration.
 *
 * <p>This class deliberately reads exact environment key names (for example
 * {@code MCP_DB_DIALECT}) instead of relying on relaxed Spring binding. That
 * makes the fail-closed startup gate explicit and keeps the key list auditable.
 */
public record EnvProperties(
        String dbDialect,
        String dbUrl,
        String dbUsername,
        String dbPassword,
        int dbPoolMax,
        String redisHost,
        int redisPort,
        String redisPassword,
        int redisDb,
        String sessionStore,
        int snowflakeWorkerId,
        String authMode,
        String jwtSecret,
        boolean prodProfile,
        String storageBackend,
        Path storageLocalRoot,
        List<Integer> ssrfAllowedPorts,
        int serverPort,
        String logLevel,
        Duration negotiatedVersionTtl,
        String rootInitPassword,
        String apifoxApiBaseUrl,
        String apifoxAccessToken,
        int apifoxTimeoutMs) {

    /** All registered env-only keys, plus the test-only database selector and reserved S3 keys. */
    public static final Set<String> KNOWN_ENV_KEYS = Set.of(
            "MCP_DB_DIALECT",
            "MCP_DB_URL",
            "MCP_DB_USERNAME",
            "MCP_DB_PASSWORD",
            "MCP_DB_POOL_MAX",
            "MCP_REDIS_HOST",
            "MCP_REDIS_PORT",
            "MCP_REDIS_PASSWORD",
            "MCP_REDIS_DB",
            "MCP_SESSION_STORE",
            "SNOWFLAKE_WORKER_ID",
            "MCP_AUTH_MODE",
            "MCP_JWT_SECRET",
            "SPRING_PROFILES_ACTIVE",
            "MCP_STORAGE_BACKEND",
            "MCP_STORAGE_LOCAL_ROOT",
            "MCP_S3_ENDPOINT",
            "MCP_S3_REGION",
            "MCP_S3_BUCKET",
            "MCP_S3_ACCESS_KEY",
            "MCP_S3_SECRET_KEY",
            "MCP_S3_PATH_STYLE",
            "SSRF_ALLOWED_PORTS",
            "SERVER_PORT",
            "MCP_LOG_LEVEL",
            "MCP_NEGOTIATED_VERSION_TTL",
            "MCP_ROOT_INIT_PASSWORD",
            "MCP_APIFOX_API_BASE_URL",
            "MCP_APIFOX_ACCESS_TOKEN",
            "MCP_APIFOX_TIMEOUT_MS",
            // Testcontainers selector used by AbstractIntegrationTest; never read by the app.
            "MCP_TEST_DB");

    private static final Pattern SHORT_DURATION = Pattern.compile("^(\\d+)(ms|s|m|h|d)$");
    private static final Set<String> SESSION_STORES = Set.of("redis", "db", "memory");
    private static final Set<String> AUTH_MODES = Set.of("dev", "jwt");
    private static final Set<String> LOG_LEVELS = Set.of("INFO", "WARN", "ERROR");

    public record LoadResult(EnvProperties properties, List<String> errors) {
        public boolean ok() {
            return errors.isEmpty();
        }
    }

    public static LoadResult load(Environment environment) {
        return load(environment, System.getenv().keySet());
    }

    public static LoadResult load(Environment environment, Set<String> environmentKeys) {
        List<String> errors = new ArrayList<>();

        for (String key : environmentKeys) {
            if (key.startsWith("MCP_") && !KNOWN_ENV_KEYS.contains(key)) {
                errors.add("Unknown MCP_* environment variable: " + key);
            }
        }

        String dbDialect = requiredString(environment, "MCP_DB_DIALECT", errors);
        if (dbDialect != null) {
            dbDialect = dbDialect.toLowerCase(Locale.ROOT);
            if (!dbDialect.equals("mysql") && !dbDialect.equals("postgresql")) {
                errors.add("MCP_DB_DIALECT must be 'mysql' or 'postgresql'");
            }
        }
        String dbUrl = requiredString(environment, "MCP_DB_URL", errors);
        if ("mysql".equals(dbDialect) && dbUrl != null && !dbUrl.contains("connectionTimeZone=UTC")) {
            errors.add("MCP_DB_URL must contain connectionTimeZone=UTC when MCP_DB_DIALECT=mysql");
        }
        String dbUsername = requiredString(environment, "MCP_DB_USERNAME", errors);
        String dbPassword = requiredSecret(environment, "MCP_DB_PASSWORD", errors);
        int dbPoolMax = readInt(environment, "MCP_DB_POOL_MAX", 20, 1, 100, false, errors);

        String redisHost = requiredString(environment, "MCP_REDIS_HOST", errors);
        int redisPort = readInt(environment, "MCP_REDIS_PORT", 6379, 1, 65535, false, errors);
        String redisPassword = optionalSecret(environment, "MCP_REDIS_PASSWORD");
        int redisDb = readInt(environment, "MCP_REDIS_DB", 0, 0, 15, false, errors);

        String sessionStore = optionalString(environment, "MCP_SESSION_STORE", "redis");
        sessionStore = sessionStore.toLowerCase(Locale.ROOT);
        if (!SESSION_STORES.contains(sessionStore)) {
            errors.add("MCP_SESSION_STORE must be one of redis, db, memory");
        }

        int workerId = readInt(environment, "SNOWFLAKE_WORKER_ID", 0, 0, 31, true, errors);

        String authMode = optionalString(environment, "MCP_AUTH_MODE", "jwt").toLowerCase(Locale.ROOT);
        if (!AUTH_MODES.contains(authMode)) {
            errors.add("MCP_AUTH_MODE must be 'dev' or 'jwt'");
        }
        String jwtSecret = requiredSecret(environment, "MCP_JWT_SECRET", errors);
        if (jwtSecret != null && jwtSecret.length() < 32) {
            errors.add("MCP_JWT_SECRET must be at least 32 characters long");
        }

        boolean prodProfile = isProdProfile(environment);
        if ("dev".equals(authMode) && prodProfile) {
            errors.add("MCP_AUTH_MODE=dev is forbidden when SPRING_PROFILES_ACTIVE includes prod");
        }

        String storageBackend = optionalString(environment, "MCP_STORAGE_BACKEND", "local").toLowerCase(Locale.ROOT);
        if (!"local".equals(storageBackend)) {
            errors.add("MCP_STORAGE_BACKEND must be 'local'; S3 is not implemented in this phase");
        }
        Path storageLocalRoot = null;
        if ("local".equals(storageBackend)) {
            String root = requiredString(environment, "MCP_STORAGE_LOCAL_ROOT", errors);
            if (root != null) {
                storageLocalRoot = validateStorageRoot(root, errors);
            }
        }

        List<Integer> ssrfAllowedPorts = parsePorts(
                optionalString(environment, "SSRF_ALLOWED_PORTS", "80,443"), errors);
        int serverPort = readInt(environment, "SERVER_PORT", 8080, 1, 65535, false, errors);
        String logLevel = optionalString(environment, "MCP_LOG_LEVEL", "INFO").toUpperCase(Locale.ROOT);
        if (!LOG_LEVELS.contains(logLevel)) {
            errors.add("MCP_LOG_LEVEL must be one of INFO, WARN, ERROR");
        }
        Duration negotiatedVersionTtl = parseDuration(
                optionalString(environment, "MCP_NEGOTIATED_VERSION_TTL", "24h"), errors);
        String rootInitPassword = optionalSecret(environment, "MCP_ROOT_INIT_PASSWORD");
        String apifoxApiBaseUrl = normalizeApifoxBaseUrl(
                optionalString(environment, "MCP_APIFOX_API_BASE_URL", "https://api.apifox.com"), errors);
        String apifoxAccessToken = optionalSecret(environment, "MCP_APIFOX_ACCESS_TOKEN");
        int apifoxTimeoutMs = readInt(
                environment, "MCP_APIFOX_TIMEOUT_MS", 15000, 500, 60000, false, errors);

        EnvProperties properties = new EnvProperties(
                dbDialect,
                dbUrl,
                dbUsername,
                dbPassword,
                dbPoolMax,
                redisHost,
                redisPort,
                redisPassword,
                redisDb,
                sessionStore,
                workerId,
                authMode,
                jwtSecret,
                prodProfile,
                storageBackend,
                storageLocalRoot,
                List.copyOf(ssrfAllowedPorts),
                serverPort,
                logLevel,
                negotiatedVersionTtl,
                rootInitPassword,
                apifoxApiBaseUrl,
                apifoxAccessToken,
                apifoxTimeoutMs);
        return new LoadResult(properties, List.copyOf(errors));
    }

    private static String normalizeApifoxBaseUrl(String raw, List<String> errors) {
        String value = raw == null ? "" : raw.trim();
        while (value.endsWith("/")) {
            value = value.substring(0, value.length() - 1);
        }
        try {
            URI uri = new URI(value);
            String scheme = uri.getScheme();
            boolean httpScheme = "http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme);
            if (!uri.isAbsolute()
                    || !httpScheme
                    || uri.getHost() == null
                    || uri.getHost().isBlank()
                    || uri.getUserInfo() != null
                    || uri.getRawQuery() != null
                    || uri.getRawFragment() != null) {
                errors.add("MCP_APIFOX_API_BASE_URL must be an absolute http(s) URL without userinfo/query/fragment");
                return value;
            }
            return value;
        } catch (URISyntaxException ex) {
            errors.add("MCP_APIFOX_API_BASE_URL must be an absolute http(s) URL without userinfo/query/fragment");
            return value;
        }
    }

    private static boolean isProdProfile(Environment environment) {
        String raw = environment.getProperty("SPRING_PROFILES_ACTIVE");
        if (raw != null) {
            for (String profile : raw.split(",")) {
                if ("prod".equalsIgnoreCase(profile.trim())) {
                    return true;
                }
            }
        }
        for (String profile : environment.getActiveProfiles()) {
            if ("prod".equalsIgnoreCase(profile.trim())) {
                return true;
            }
        }
        return false;
    }

    private static String requiredString(Environment environment, String key, List<String> errors) {
        String value = readTrimmed(environment, key);
        if (value == null) {
            errors.add(key + " is required");
        }
        return value;
    }

    private static String requiredSecret(Environment environment, String key, List<String> errors) {
        String value = readSecret(environment, key);
        if (value == null) {
            errors.add(key + " is required");
        }
        return value;
    }

    private static String optionalString(Environment environment, String key, String defaultValue) {
        String value = readTrimmed(environment, key);
        return value == null ? defaultValue : value;
    }

    private static String optionalSecret(Environment environment, String key) {
        return readSecret(environment, key);
    }

    private static String readTrimmed(Environment environment, String key) {
        String value = environment.getProperty(key);
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String readSecret(Environment environment, String key) {
        String value = environment.getProperty(key);
        if (value == null || value.isBlank()) {
            return null;
        }
        return value;
    }

    private static int readInt(
            Environment environment,
            String key,
            int defaultValue,
            int min,
            int max,
            boolean required,
            List<String> errors) {
        String raw = readTrimmed(environment, key);
        if (raw == null) {
            if (required) {
                errors.add(key + " is required");
            }
            return defaultValue;
        }
        try {
            int value = Integer.parseInt(raw);
            if (value < min || value > max) {
                errors.add(key + " must be between " + min + " and " + max);
                return defaultValue;
            }
            return value;
        } catch (NumberFormatException ex) {
            errors.add(key + " must be an integer between " + min + " and " + max);
            return defaultValue;
        }
    }

    private static List<Integer> parsePorts(String raw, List<String> errors) {
        LinkedHashSet<Integer> unique = new LinkedHashSet<>();
        List<Integer> parsed = new ArrayList<>();
        for (String part : raw.split(",", -1)) {
            String token = part.trim();
            if (token.isEmpty()) {
                errors.add("SSRF_ALLOWED_PORTS contains an empty port entry");
                continue;
            }
            try {
                int port = Integer.parseInt(token);
                if (port < 1 || port > 65535) {
                    errors.add("SSRF_ALLOWED_PORTS entries must be between 1 and 65535");
                    continue;
                }
                if (unique.add(port)) {
                    parsed.add(port);
                }
            } catch (NumberFormatException ex) {
                errors.add("SSRF_ALLOWED_PORTS must be a comma-separated list of ports");
            }
        }
        if (parsed.isEmpty()) {
            errors.add("SSRF_ALLOWED_PORTS must contain at least one valid port");
        }
        return parsed;
    }

    private static Duration parseDuration(String raw, List<String> errors) {
        try {
            Duration duration;
            Matcher matcher = SHORT_DURATION.matcher(raw);
            if (matcher.matches()) {
                long amount = Long.parseLong(matcher.group(1));
                duration = switch (matcher.group(2)) {
                    case "ms" -> Duration.ofMillis(amount);
                    case "s" -> Duration.ofSeconds(amount);
                    case "m" -> Duration.ofMinutes(amount);
                    case "h" -> Duration.ofHours(amount);
                    case "d" -> Duration.ofDays(amount);
                    default -> throw new IllegalStateException("unreachable duration unit");
                };
            } else {
                duration = Duration.parse(raw);
            }
            if (duration.isZero() || duration.isNegative()) {
                errors.add("MCP_NEGOTIATED_VERSION_TTL must be a positive duration");
                return Duration.ofHours(24);
            }
            return duration;
        } catch (DateTimeParseException | NumberFormatException ex) {
            errors.add("MCP_NEGOTIATED_VERSION_TTL must be a duration such as 24h or PT24H");
            return Duration.ofHours(24);
        }
    }

    private static Path validateStorageRoot(String raw, List<String> errors) {
        try {
            Path path = Path.of(raw);
            Files.createDirectories(path);
            if (!Files.isDirectory(path) || !Files.isWritable(path)) {
                errors.add("MCP_STORAGE_LOCAL_ROOT must be a writable directory");
                return null;
            }
            return path.toAbsolutePath().normalize();
        } catch (Exception ex) {
            errors.add("MCP_STORAGE_LOCAL_ROOT is not creatable or not writable");
            return null;
        }
    }

    @Override
    public String toString() {
        return "EnvProperties["
                + "dbDialect=" + dbDialect
                + ", dbUrl=" + dbUrl
                + ", dbUsername=" + dbUsername
                + ", dbPoolMax=" + dbPoolMax
                + ", redisHost=" + redisHost
                + ", redisPort=" + redisPort
                + ", redisDb=" + redisDb
                + ", sessionStore=" + sessionStore
                + ", snowflakeWorkerId=" + snowflakeWorkerId
                + ", authMode=" + authMode
                + ", prodProfile=" + prodProfile
                + ", storageBackend=" + storageBackend
                + ", storageLocalRoot=" + storageLocalRoot
                + ", ssrfAllowedPorts=" + ssrfAllowedPorts
                + ", serverPort=" + serverPort
                + ", logLevel=" + logLevel
                + ", negotiatedVersionTtl=" + negotiatedVersionTtl
                + ", apifoxApiBaseUrl=" + apifoxApiBaseUrl
                + ", apifoxTimeoutMs=" + apifoxTimeoutMs
                + ", secrets=<redacted>]";
    }
}
