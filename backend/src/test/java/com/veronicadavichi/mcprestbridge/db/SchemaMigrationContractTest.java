package com.veronicadavichi.mcprestbridge.db;

import static org.assertj.core.api.Assertions.assertThat;

import com.veronicadavichi.mcprestbridge.config.DataSourceConfig;
import com.veronicadavichi.mcprestbridge.config.FlywayConfig;
import com.veronicadavichi.mcprestbridge.support.TestEnv;
import com.zaxxer.hikari.HikariDataSource;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.text.Normalizer;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class SchemaMigrationContractTest {

    private static final Set<String> EXPECTED_TABLES = Set.of(
            "mcp_tenant", "mcp_user", "mcp_config", "mcp_service", "mcp_service_auth_param",
            "mcp_tag", "mcp_service_tag", "mcp_tool", "mcp_import_session", "mcp_client_token",
            "mcp_token_service_scope", "mcp_change_request", "mcp_user_notification",
            "mcp_operation_log", "mcp_artifact", "mcp_session", "mcp_negotiated_version",
            "mcp_agent_audit");

    private static final Set<String> EXPECTED_UNIQUE_INDEXES = Set.of(
            "mcp_tenant.uk_tenant_code", "mcp_tenant.uk_tenant_name",
            "mcp_user.uk_user_username", "mcp_user.uk_user_external",
            "mcp_config.uk_config", "mcp_service.uk_service_name",
            "mcp_service_auth_param.uk_auth_service_mcpname", "mcp_tag.uk_tag_name",
            "mcp_tool.uk_tool_name", "mcp_client_token.uk_token",
            "mcp_change_request.uk_request_dedup");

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

    private static HikariDataSource mysql;
    private static HikariDataSource postgres;

    @BeforeAll
    static void migrateBothDatabases() throws Exception {
        Path storageRoot = Files.createTempDirectory("mcp-schema-test");
        String mysqlUrl = MYSQL.getJdbcUrl() + (MYSQL.getJdbcUrl().contains("?") ? "&" : "?")
                + "connectionTimeZone=UTC";
        mysql = new DataSourceConfig().dataSource(
                TestEnv.guard("mysql", mysqlUrl, MYSQL.getUsername(), MYSQL.getPassword(), storageRoot));
        postgres = new DataSourceConfig().dataSource(
                TestEnv.guard("postgresql", POSTGRES.getJdbcUrl(), POSTGRES.getUsername(),
                        POSTGRES.getPassword(), storageRoot));
        FlywayConfig.createFlyway(mysql, "mysql").migrate();
        FlywayConfig.createFlyway(postgres, "postgresql").migrate();
    }

    @AfterAll
    static void closeDataSources() {
        if (mysql != null) {
            mysql.close();
        }
        if (postgres != null) {
            postgres.close();
        }
    }

    @Test
    void databasesContainTheSameEighteenTablesColumnsAndUniqueIndexes() throws Exception {
        assertThat(tables(mysql)).isEqualTo(EXPECTED_TABLES);
        assertThat(tables(postgres)).isEqualTo(EXPECTED_TABLES);
        assertThat(columns(postgres)).isEqualTo(columns(mysql));
        assertThat(uniqueIndexes(postgres)).isEqualTo(uniqueIndexes(mysql));
        assertThat(uniqueIndexes(mysql).keySet()).isEqualTo(EXPECTED_UNIQUE_INDEXES);
        assertThat(migrationCount(mysql)).isEqualTo(5);
        assertThat(migrationCount(postgres)).isEqualTo(5);
    }

    @Test
    void seedsDefaultTenantAndThreeBuiltInTagsWithoutRootOrConfig() throws Exception {
        assertSeedRows(mysql);
        assertSeedRows(postgres);
    }

    @Test
    void seedScriptIsIdempotentWhenReExecuted() throws Exception {
        assertThat(tenantCount(mysql)).isEqualTo(1);
        assertThat(tagCount(mysql)).isEqualTo(3);
        assertThat(tenantCount(postgres)).isEqualTo(1);
        assertThat(tagCount(postgres)).isEqualTo(3);

        reapplySeed(mysql, "mysql");
        reapplySeed(postgres, "postgresql");

        assertThat(tenantCount(mysql)).isEqualTo(1);
        assertThat(tagCount(mysql)).isEqualTo(3);
        assertThat(tenantCount(postgres)).isEqualTo(1);
        assertThat(tagCount(postgres)).isEqualTo(3);
    }

    @Test
    void nameUniquenessSixCasesAgreeAcrossBothDatabases() throws Exception {
        assertNameUniquenessCases(mysql);
        assertNameUniquenessCases(postgres);
    }

    @Test
    void migrationFilesArePairedAndContainNoForbiddenDdlConstructs() throws Exception {
        Path root = Path.of("src/main/resources/db/migration");
        List<String> mysqlFiles;
        List<String> postgresFiles;
        try (Stream<Path> files = Files.list(root.resolve("mysql"))) {
            mysqlFiles = files.map(path -> path.getFileName().toString()).sorted().toList();
        }
        try (Stream<Path> files = Files.list(root.resolve("postgresql"))) {
            postgresFiles = files.map(path -> path.getFileName().toString()).sorted().toList();
        }
        List<String> expected = List.of(
                "V1__init_tenant_user.sql",
                "V2__init_service_tool.sql",
                "V3__init_runtime.sql",
                "V4__init_seed.sql",
                "V5__agent_mcp.sql");
        assertThat(mysqlFiles).isEqualTo(expected);
        assertThat(postgresFiles).isEqualTo(expected);

        List<Path> migrationPaths = new ArrayList<>();
        mysqlFiles.forEach(name -> migrationPaths.add(root.resolve("mysql").resolve(name)));
        postgresFiles.forEach(name -> migrationPaths.add(root.resolve("postgresql").resolve(name)));
        String allSql = migrationPaths.stream()
                .map(SchemaMigrationContractTest::read)
                .reduce("", (left, right) -> left + "\n" + right);

        List<Pattern> forbidden = List.of(
                Pattern.compile("(?i)\\bFOREIGN\\s+KEY\\b"),
                Pattern.compile("(?i)\\bCHECK\\s*\\("),
                Pattern.compile("(?i)\\bAUTO_INCREMENT\\b"),
                Pattern.compile("(?i)\\b(?:BIG|SMALL)?SERIAL\\b"),
                Pattern.compile("(?i)\\bGENERATED\\s+ALWAYS\\b"),
                Pattern.compile("(?i)\\bCREATE\\s+(?:UNIQUE\\s+)?INDEX\\b[^;]*\\bWHERE\\b"),
                Pattern.compile("(?i)\\bTEXT\\b"),
                Pattern.compile("(?i)\\butf8(?!mb4)"),
                Pattern.compile("(?i)\\bON\\s+DUPLICATE\\s+KEY\\b"),
                Pattern.compile("(?i)\\bON\\s+CONFLICT\\b"),
                Pattern.compile("(?i)\\bINSERT\\s+IGNORE\\b"),
                Pattern.compile("(?i)\\bREPLACE\\s+INTO\\b"),
                Pattern.compile("(?i)\\bDELETE\\b[^;]*\\bLIMIT\\b"),
                Pattern.compile("(?i)\\bNULLS\\s+(?:FIRST|LAST)\\b"),
                Pattern.compile("`"));
        for (Pattern pattern : forbidden) {
            assertThat(pattern.matcher(allSql).find())
                    .as("DDL must not match forbidden pattern %s", pattern.pattern())
                    .isFalse();
        }
    }

    private static void assertSeedRows(HikariDataSource ds) throws Exception {
        try (Connection connection = ds.getConnection(); Statement statement = connection.createStatement()) {
            try (ResultSet rs = statement.executeQuery("""
                    SELECT code, name, name_norm, status, route_mode, created_by, version, deleted_seq
                    FROM mcp_tenant WHERE id = 1""")) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getString("code")).isEqualTo("default");
                assertThat(rs.getString("name")).isEqualTo("默认租户");
                assertThat(rs.getString("name_norm")).isEqualTo("默认租户");
                assertThat(rs.getString("status")).isEqualTo("ACTIVE");
                assertThat(rs.getString("route_mode")).isEqualTo("SHARED_TABLE");
                assertThat(rs.getLong("created_by")).isZero();
                assertThat(rs.getInt("version")).isZero();
                assertThat(rs.getLong("deleted_seq")).isZero();
                assertThat(rs.next()).isFalse();
            }
            try (ResultSet rs = statement.executeQuery("""
                    SELECT id, name, name_norm, color, created_by
                    FROM mcp_tag WHERE tenant_id = 1 ORDER BY id""")) {
                List<String> rows = new ArrayList<>();
                while (rs.next()) {
                    assertThat(rs.getObject("created_by")).isNull();
                    rows.add(rs.getLong("id") + ":" + rs.getString("name") + ":"
                            + rs.getString("name_norm") + ":" + rs.getString("color"));
                }
                assertThat(rows).containsExactly(
                        "1:示例:示例:#1677FF",
                        "2:内部:内部:#52C41A",
                        "3:公开:公开:#FA8C16");
            }
            assertThat(count(statement, "mcp_user")).isZero();
            assertThat(count(statement, "mcp_config")).isZero();
        }
    }

    private static void assertNameUniquenessCases(HikariDataSource ds) throws Exception {
        assertThat(insertService(ds, 1001, 1, "Weather", normalize("Weather"), 0)).isTrue();
        assertThat(insertService(ds, 1002, 1, "weather", normalize("weather"), 0)).isFalse();

        assertThat(insertService(ds, 1003, 1, "ab", normalize("ab"), 0)).isTrue();
        assertThat(insertService(ds, 1004, 1, "ab ", normalize("ab "), 0)).isFalse();

        assertThat(insertService(ds, 1005, 1, "café", normalize("café"), 0)).isTrue();
        assertThat(insertService(ds, 1006, 1, "cafe", normalize("cafe"), 0)).isTrue();

        assertThat(insertService(ds, 1007, 1, "Full", normalize("Full"), 0)).isTrue();
        assertThat(insertService(ds, 1008, 1, "Ｆｕｌｌ", normalize("Ｆｕｌｌ"), 0)).isFalse();

        assertThat(insertService(ds, 1009, 1, "reuse", normalize("reuse"), 0)).isTrue();
        try (Connection connection = ds.getConnection();
                PreparedStatement update = connection.prepareStatement(
                        "UPDATE mcp_service SET deleted_seq = id WHERE id = 1009")) {
            assertThat(update.executeUpdate()).isEqualTo(1);
        }
        assertThat(insertService(ds, 1010, 1, "reuse", normalize("reuse"), 0)).isTrue();

        assertThat(insertService(ds, 1011, 1, "cross", normalize("cross"), 0)).isTrue();
        assertThat(insertService(ds, 1012, 2, "cross", normalize("cross"), 0)).isTrue();

        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Boolean> first = pool.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return insertService(ds, 1013, 1, "race", normalize("race"), 0);
            });
            Future<Boolean> second = pool.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return insertService(ds, 1014, 1, "race", normalize("race"), 0);
            });
            start.countDown();
            boolean firstResult = first.get(10, TimeUnit.SECONDS);
            boolean secondResult = second.get(10, TimeUnit.SECONDS);
            assertThat(firstResult ^ secondResult)
                    .as("exactly one concurrent insert of the same name_norm must succeed")
                    .isTrue();
        } finally {
            pool.shutdownNow();
        }
    }

    private static boolean insertService(
            HikariDataSource ds, long id, long tenantId, String name, String nameNorm, long deletedSeq)
            throws SQLException {
        String sql = """
                INSERT INTO mcp_service (
                    id, tenant_id, name, name_norm, short_name, url_prefix, enabled,
                    created_at, updated_at, version, deleted_seq
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""";
        try (Connection connection = ds.getConnection(); PreparedStatement insert = connection.prepareStatement(sql)) {
            Timestamp now = Timestamp.from(Instant.now());
            insert.setLong(1, id);
            insert.setLong(2, tenantId);
            insert.setString(3, name);
            insert.setString(4, nameNorm);
            insert.setString(5, "t6");
            insert.setString(6, "http://example.test");
            insert.setBoolean(7, true);
            insert.setTimestamp(8, now);
            insert.setTimestamp(9, now);
            insert.setInt(10, 0);
            insert.setLong(11, deletedSeq);
            insert.executeUpdate();
            return true;
        } catch (SQLException ex) {
            if (ex.getSQLState() != null && ex.getSQLState().startsWith("23")) {
                return false;
            }
            throw ex;
        }
    }

    private static String normalize(String value) {
        return Normalizer.normalize(value.strip(), Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
    }

    private static Set<String> tables(HikariDataSource ds) throws SQLException {
        String sql = ds == postgres
                ? "SELECT table_name FROM information_schema.tables WHERE table_schema = current_schema() "
                        + "AND table_type = 'BASE TABLE' AND table_name <> 'flyway_schema_history'"
                : "SELECT table_name FROM information_schema.tables WHERE table_schema = DATABASE() "
                        + "AND table_type = 'BASE TABLE' AND table_name <> 'flyway_schema_history'";
        Set<String> result = new LinkedHashSet<>();
        try (Connection connection = ds.getConnection();
                Statement statement = connection.createStatement();
                ResultSet rs = statement.executeQuery(sql)) {
            while (rs.next()) {
                result.add(rs.getString(1));
            }
        }
        return result;
    }

    private static Map<String, Set<String>> columns(HikariDataSource ds) throws SQLException {
        String sql = ds == postgres
                ? "SELECT table_name, column_name FROM information_schema.columns WHERE table_schema = current_schema() "
                        + "AND table_name <> 'flyway_schema_history' ORDER BY table_name, ordinal_position"
                : "SELECT table_name, column_name FROM information_schema.columns WHERE table_schema = DATABASE() "
                        + "AND table_name <> 'flyway_schema_history' ORDER BY table_name, ordinal_position";
        Map<String, Set<String>> result = new LinkedHashMap<>();
        try (Connection connection = ds.getConnection();
                Statement statement = connection.createStatement();
                ResultSet rs = statement.executeQuery(sql)) {
            while (rs.next()) {
                result.computeIfAbsent(rs.getString(1), key -> new LinkedHashSet<>()).add(rs.getString(2));
            }
        }
        return result;
    }

    private static Map<String, String> uniqueIndexes(HikariDataSource ds) throws SQLException {
        String sql = ds == postgres
                ? """
                  SELECT t.relname AS table_name, i.relname AS index_name,
                         string_agg(a.attname, ',' ORDER BY k.ord) AS cols
                  FROM pg_index ix
                  JOIN pg_class t ON t.oid = ix.indrelid
                  JOIN pg_class i ON i.oid = ix.indexrelid
                  JOIN pg_namespace n ON n.oid = t.relnamespace
                  CROSS JOIN LATERAL unnest(ix.indkey::smallint[]) WITH ORDINALITY AS k(attnum, ord)
                  JOIN pg_attribute a ON a.attrelid = t.oid AND a.attnum = k.attnum
                  WHERE ix.indisunique AND NOT ix.indisprimary AND n.nspname = current_schema()
                  GROUP BY t.relname, i.relname"""
                : """
                  SELECT table_name, index_name,
                         GROUP_CONCAT(column_name ORDER BY seq_in_index SEPARATOR ',') AS cols
                  FROM information_schema.statistics
                  WHERE table_schema = DATABASE() AND non_unique = 0 AND index_name <> 'PRIMARY'
                  GROUP BY table_name, index_name""";
        Map<String, String> result = new LinkedHashMap<>();
        try (Connection connection = ds.getConnection();
                Statement statement = connection.createStatement();
                ResultSet rs = statement.executeQuery(sql)) {
            while (rs.next()) {
                result.put(rs.getString("table_name") + "." + rs.getString("index_name"), rs.getString("cols"));
            }
        }
        return result;
    }

    private static int migrationCount(HikariDataSource ds) throws SQLException {
        try (Connection connection = ds.getConnection();
                Statement statement = connection.createStatement();
                ResultSet rs = statement.executeQuery(
                        "SELECT COUNT(*) FROM flyway_schema_history WHERE success = " + (ds == postgres ? "true" : "1"))) {
            assertThat(rs.next()).isTrue();
            return rs.getInt(1);
        }
    }

    private static int tenantCount(HikariDataSource ds) throws SQLException {
        try (Connection connection = ds.getConnection();
                Statement statement = connection.createStatement()) {
            return count(statement, "mcp_tenant");
        }
    }

    private static int tagCount(HikariDataSource ds) throws SQLException {
        try (Connection connection = ds.getConnection();
                Statement statement = connection.createStatement()) {
            return count(statement, "mcp_tag");
        }
    }

    private static int count(Statement statement, String table) throws SQLException {
        try (ResultSet rs = statement.executeQuery("SELECT COUNT(*) FROM " + table)) {
            assertThat(rs.next()).isTrue();
            return rs.getInt(1);
        }
    }

    private static void reapplySeed(HikariDataSource ds, String dialect) throws Exception {
        String resource = "db/migration/" + dialect + "/V4__init_seed.sql";
        try (var stream = SchemaMigrationContractTest.class.getClassLoader().getResourceAsStream(resource)) {
            assertThat(stream).as("seed resource %s", resource).isNotNull();
            String script = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            try (Connection connection = ds.getConnection(); Statement statement = connection.createStatement()) {
                for (String sql : script.split(";")) {
                    if (!sql.isBlank()) {
                        statement.execute(sql);
                    }
                }
            }
        }
    }

    private static String read(Path path) {
        try {
            return Files.readString(path, StandardCharsets.UTF_8);
        } catch (Exception ex) {
            throw new IllegalStateException("Cannot read " + path, ex);
        }
    }
}
