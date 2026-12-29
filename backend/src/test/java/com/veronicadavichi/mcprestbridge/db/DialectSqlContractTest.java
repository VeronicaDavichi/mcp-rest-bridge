package com.veronicadavichi.mcprestbridge.db;

import static org.assertj.core.api.Assertions.assertThat;

import com.veronicadavichi.mcprestbridge.config.DataSourceConfig;
import com.veronicadavichi.mcprestbridge.config.FlywayConfig;
import com.veronicadavichi.mcprestbridge.config.MybatisPlusConfig;
import com.veronicadavichi.mcprestbridge.infra.mapper.DialectSqlMapper;
import com.veronicadavichi.mcprestbridge.infra.entity.TrafficBucketRow;
import com.veronicadavichi.mcprestbridge.support.TestEnv;
import com.zaxxer.hikari.HikariDataSource;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.xml.parsers.DocumentBuilderFactory;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

@Testcontainers
class DialectSqlContractTest {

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

    private static final List<Db> DATABASES = new ArrayList<>();
    private static HikariDataSource mysql;
    private static HikariDataSource postgres;

    record Db(String name, HikariDataSource dataSource, SqlSessionTemplate template) {
    }

    @BeforeAll
    static void setUp() throws Exception {
        Path storageRoot = Files.createTempDirectory("mcp-dialect-test");
        String mysqlUrl = MYSQL.getJdbcUrl() + (MYSQL.getJdbcUrl().contains("?") ? "&" : "?")
                + "connectionTimeZone=UTC";
        mysql = new DataSourceConfig().dataSource(
                TestEnv.guard("mysql", mysqlUrl, MYSQL.getUsername(), MYSQL.getPassword(), storageRoot));
        postgres = new DataSourceConfig().dataSource(
                TestEnv.guard("postgresql", POSTGRES.getJdbcUrl(), POSTGRES.getUsername(),
                        POSTGRES.getPassword(), storageRoot));
        FlywayConfig.createFlyway(mysql, "mysql").migrate();
        FlywayConfig.createFlyway(postgres, "postgresql").migrate();
        DATABASES.add(new Db("mysql", mysql, new SqlSessionTemplate(buildFactory(mysql))));
        DATABASES.add(new Db("postgresql", postgres, new SqlSessionTemplate(buildFactory(postgres))));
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
    void clearTables() throws Exception {
        for (Db db : DATABASES) {
            try (Connection connection = db.dataSource().getConnection();
                    Statement statement = connection.createStatement()) {
                statement.executeUpdate("DELETE FROM mcp_service_tag");
                statement.executeUpdate("DELETE FROM mcp_config");
                statement.executeUpdate("DELETE FROM mcp_operation_log");
                statement.executeUpdate("DELETE FROM mcp_import_session");
            }
        }
    }

    @Test
    void serviceTagInsertIsIdempotentInBothDialects() throws Exception {
        for (Db db : DATABASES) {
            DialectSqlMapper mapper = db.template().getMapper(DialectSqlMapper.class);
            Timestamp now = timestamp("2026-01-01T00:00:00Z");
            assertThat(mapper.insertServiceTagIgnore(1, 100, 200, now)).isEqualTo(1);
            assertThat(mapper.insertServiceTagIgnore(1, 100, 200, now)).isZero();
            assertThat(singleLong(db, "SELECT COUNT(*) FROM mcp_service_tag")).isEqualTo(1);
        }
    }

    @Test
    void configUpsertUpdatesUniqueRowAndIncrementsVersion() throws Exception {
        for (Db db : DATABASES) {
            DialectSqlMapper mapper = db.template().getMapper(DialectSqlMapper.class);
            Timestamp created = timestamp("2026-01-01T00:00:00Z");
            Timestamp updated = timestamp("2026-01-01T01:00:00Z");
            mapper.upsertConfig(7001, "GLOBAL", 0, "upstream_timeout_ms", "10000", "INT",
                    created, 1L, created, 1L);
            mapper.upsertConfig(7002, "GLOBAL", 0, "upstream_timeout_ms", "20000", "INT",
                    created, 2L, updated, 2L);

            try (Connection connection = db.dataSource().getConnection();
                    Statement statement = connection.createStatement();
                    ResultSet rs = statement.executeQuery("""
                            SELECT id, value, value_type, created_by, updated_by, version,
                                   created_at, updated_at
                            FROM mcp_config WHERE scope = 'GLOBAL' AND tenant_id = 0
                              AND config_key = 'upstream_timeout_ms'""")) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getLong("id")).isEqualTo(7001L);
                assertThat(rs.getString("value")).isEqualTo("20000");
                assertThat(rs.getString("value_type")).isEqualTo("INT");
                assertThat(rs.getLong("created_by")).isEqualTo(1L);
                assertThat(rs.getLong("updated_by")).isEqualTo(2L);
                assertThat(rs.getInt("version")).isEqualTo(1);
                assertThat(rs.getTimestamp("created_at").toInstant()).isEqualTo(Instant.parse("2026-01-01T00:00:00Z"));
                assertThat(rs.getTimestamp("updated_at").toInstant()).isEqualTo(Instant.parse("2026-01-01T01:00:00Z"));
                assertThat(rs.next()).isFalse();
            }
        }
    }

    @Test
    void trafficBucketsUseUtcNaturalBucketsAndMatchAcrossDatabases() throws Exception {
        List<Map<String, Object>> mysqlHourly = null;
        List<Map<String, Object>> postgresHourly = null;
        List<Map<String, Object>> mysqlDaily = null;
        List<Map<String, Object>> postgresDaily = null;
        for (Db db : DATABASES) {
            insertOperationLog(db.dataSource(), 1, 1, "MCP", "TOOLS_CALL", "SUCCESS",
                    "2026-01-01T10:15:00Z", 100);
            insertOperationLog(db.dataSource(), 2, 1, "MCP", "TOOLS_CALL", "FAIL",
                    "2026-01-01T10:45:00Z", 300);
            insertOperationLog(db.dataSource(), 3, 1, "CONSOLE", "TOOLS_CALL", "SUCCESS",
                    "2026-01-01T10:30:00Z", 500);
            insertOperationLog(db.dataSource(), 4, 2, "MCP", "TOOLS_CALL", "SUCCESS",
                    "2026-01-01T10:30:00Z", 700);
            insertOperationLog(db.dataSource(), 5, 1, "MCP", "TOOLS_CALL", "SUCCESS",
                    "2026-01-02T01:00:00Z", 50);

            DialectSqlMapper mapper = db.template().getMapper(DialectSqlMapper.class);
            List<TrafficBucketRow> hourly = mapper.trafficHourly(
                    1, timestamp("2026-01-01T10:00:00Z"), timestamp("2026-01-01T11:00:00Z"));
            List<TrafficBucketRow> daily = mapper.trafficDaily(
                    1, timestamp("2026-01-01T00:00:00Z"), timestamp("2026-01-03T00:00:00Z"));
            List<Map<String, Object>> hourlyMaps = hourly.stream().map(DialectSqlContractTest::rowMap).toList();
            List<Map<String, Object>> dailyMaps = daily.stream().map(DialectSqlContractTest::rowMap).toList();
            if ("mysql".equals(db.name())) {
                mysqlHourly = hourlyMaps;
                mysqlDaily = dailyMaps;
            } else {
                postgresHourly = hourlyMaps;
                postgresDaily = dailyMaps;
            }
        }

        assertThat(mysqlHourly).isEqualTo(List.of(Map.of(
                "bucketStart", "2026-01-01 10:00:00", "calls", 2L, "failures", 1L, "avgDurationMs", 200L)));
        assertThat(postgresHourly).isEqualTo(mysqlHourly);
        assertThat(mysqlDaily).isEqualTo(List.of(
                Map.of("bucketStart", "2026-01-01 00:00:00", "calls", 2L, "failures", 1L, "avgDurationMs", 200L),
                Map.of("bucketStart", "2026-01-02 00:00:00", "calls", 1L, "failures", 0L, "avgDurationMs", 50L)));
        assertThat(postgresDaily).isEqualTo(mysqlDaily);
    }

    @Test
    void expiredImportDeleteIsLimitedAndConsistentAcrossDatabases() throws Exception {
        for (Db db : DATABASES) {
            insertImportSession(db.dataSource(), 11, "2026-01-01T00:00:00Z");
            insertImportSession(db.dataSource(), 12, "2026-01-01T00:10:00Z");
            insertImportSession(db.dataSource(), 13, "2026-01-01T00:20:00Z");
            insertImportSession(db.dataSource(), 14, "2026-02-01T00:00:00Z");
            insertImportSession(db.dataSource(), 15, "2026-01-01T00:30:00Z");

            DialectSqlMapper mapper = db.template().getMapper(DialectSqlMapper.class);
            int deleted = mapper.deleteExpiredImportSessions(
                    timestamp("2026-01-15T00:00:00Z"), 2);
            assertThat(deleted).isEqualTo(2);
            assertThat(ids(db, "SELECT id FROM mcp_import_session ORDER BY id"))
                    .containsExactly(13L, 14L, 15L);
        }
    }

    @Test
    void everyDialectStatementHasExactlyOneMysqlAndOnePostgresImplementation() throws Exception {
        Path mapperFile = Path.of("src/main/resources/mapper/DialectSqlMapper.xml");
        Document document = parseMapper(mapperFile);
        NodeList statements = document.getElementsByTagName("*");
        Map<String, List<String>> byId = new LinkedHashMap<>();
        for (int i = 0; i < statements.getLength(); i++) {
            Element element = (Element) statements.item(i);
            if (!List.of("select", "insert", "update", "delete").contains(element.getTagName())) {
                continue;
            }
            byId.computeIfAbsent(element.getAttribute("id"), key -> new ArrayList<>())
                    .add(element.getAttribute("databaseId"));
        }
        assertThat(byId).containsOnlyKeys(
                "insertServiceTagIgnore", "upsertConfig", "trafficHourly", "trafficDaily",
                "deleteExpiredImportSessions");
        byId.forEach((id, dialects) -> {
            assertThat(dialects).as("statement %s", id).containsExactlyInAnyOrder("mysql", "postgresql");
        });
    }

    private static Document parseMapper(Path mapperFile) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
        factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
        factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
        factory.setXIncludeAware(false);
        factory.setExpandEntityReferences(false);
        var builder = factory.newDocumentBuilder();
        builder.setEntityResolver((publicId, systemId) -> new InputSource(new StringReader("")));
        return builder.parse(mapperFile.toFile());
    }

    private static SqlSessionFactory buildFactory(HikariDataSource dataSource) throws Exception {
        SqlSessionFactoryBean factoryBean = new SqlSessionFactoryBean();
        factoryBean.setDataSource(dataSource);
        factoryBean.setMapperLocations(
                new PathMatchingResourcePatternResolver().getResources("classpath*:mapper/**/*.xml"));
        factoryBean.setDatabaseIdProvider(new MybatisPlusConfig().databaseIdProvider());
        org.apache.ibatis.session.Configuration configuration =
                new org.apache.ibatis.session.Configuration();
        configuration.setMapUnderscoreToCamelCase(true);
        factoryBean.setConfiguration(configuration);
        factoryBean.afterPropertiesSet();
        SqlSessionFactory factory = factoryBean.getObject();
        if (!factory.getConfiguration().hasMapper(DialectSqlMapper.class)) {
            factory.getConfiguration().addMapper(DialectSqlMapper.class);
        }
        return factory;
    }

    private static void insertOperationLog(
            HikariDataSource dataSource, long id, long tenantId, String source, String action,
            String result, String createdAt, Integer durationMs) throws SQLException {
        String sql = """
                INSERT INTO mcp_operation_log (
                    id, tenant_id, source, action, result, duration_ms, created_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?)""";
        try (Connection connection = dataSource.getConnection(); PreparedStatement insert = connection.prepareStatement(sql)) {
            insert.setLong(1, id);
            insert.setLong(2, tenantId);
            insert.setString(3, source);
            insert.setString(4, action);
            insert.setString(5, result);
            if (durationMs == null) {
                insert.setNull(6, java.sql.Types.INTEGER);
            } else {
                insert.setInt(6, durationMs);
            }
            insert.setTimestamp(7, timestamp(createdAt));
            insert.executeUpdate();
        }
    }

    private static void insertImportSession(HikariDataSource dataSource, long id, String expiresAt)
            throws SQLException {
        String sql = """
                INSERT INTO mcp_import_session (
                    id, tenant_id, service_id, status, file_name, file_size, file_path,
                    expires_at, created_at, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""";
        try (Connection connection = dataSource.getConnection(); PreparedStatement insert = connection.prepareStatement(sql)) {
            Timestamp now = timestamp("2025-12-31T00:00:00Z");
            insert.setLong(1, id);
            insert.setLong(2, 1);
            insert.setLong(3, 1);
            insert.setString(4, "PARSED");
            insert.setString(5, "file.json");
            insert.setLong(6, 1);
            insert.setString(7, "/tmp/file.json");
            insert.setTimestamp(8, timestamp(expiresAt));
            insert.setTimestamp(9, now);
            insert.setTimestamp(10, now);
            insert.executeUpdate();
        }
    }

    private static long singleLong(Db db, String sql) throws SQLException {
        try (Connection connection = db.dataSource().getConnection();
                Statement statement = connection.createStatement();
                ResultSet rs = statement.executeQuery(sql)) {
            assertThat(rs.next()).isTrue();
            return rs.getLong(1);
        }
    }

    private static List<Long> ids(Db db, String sql) throws SQLException {
        List<Long> ids = new ArrayList<>();
        try (Connection connection = db.dataSource().getConnection();
                Statement statement = connection.createStatement();
                ResultSet rs = statement.executeQuery(sql)) {
            while (rs.next()) {
                ids.add(rs.getLong(1));
            }
        }
        return ids;
    }

    private static Timestamp timestamp(String iso) {
        return Timestamp.from(Instant.parse(iso));
    }

    private static Map<String, Object> rowMap(TrafficBucketRow row) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("bucketStart", row.getBucketStart());
        map.put("calls", row.getCalls());
        map.put("failures", row.getFailures());
        map.put("avgDurationMs", row.getAvgDurationMs());
        return map;
    }
}
