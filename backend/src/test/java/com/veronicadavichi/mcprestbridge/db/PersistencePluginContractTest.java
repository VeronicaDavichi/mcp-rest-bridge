package com.veronicadavichi.mcprestbridge.db;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.config.GlobalConfig;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.DynamicTableNameInnerInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.OptimisticLockerInnerInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.TenantLineInnerInterceptor;
import com.veronicadavichi.mcprestbridge.common.BizException;
import com.veronicadavichi.mcprestbridge.common.ErrorCode;
import com.veronicadavichi.mcprestbridge.config.DataSourceConfig;
import com.veronicadavichi.mcprestbridge.config.FlywayConfig;
import com.veronicadavichi.mcprestbridge.config.MybatisPlusConfig;
import com.veronicadavichi.mcprestbridge.config.StartupGuard;
import com.veronicadavichi.mcprestbridge.infra.config.CleanupSqlSessionFactory;
import com.veronicadavichi.mcprestbridge.infra.config.SoftDeleteInnerInterceptor;
import com.veronicadavichi.mcprestbridge.infra.context.TenantContext;
import com.veronicadavichi.mcprestbridge.support.TestEnv;
import com.baomidou.mybatisplus.spring.MybatisSqlSessionFactoryBean;
import com.zaxxer.hikari.HikariDataSource;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionTemplate;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class PersistencePluginContractTest {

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

    private static final List<Db> DATABASES = new java.util.ArrayList<>();
    private static HikariDataSource mysql;
    private static HikariDataSource postgres;

    record Db(String name, HikariDataSource dataSource, SqlSessionTemplate template) {
    }

    @BeforeAll
    static void setUp() throws Exception {
        Path storageRoot = Files.createTempDirectory("mcp-plugin-test");
        String mysqlUrl = MYSQL.getJdbcUrl() + (MYSQL.getJdbcUrl().contains("?") ? "&" : "?")
                + "connectionTimeZone=UTC";
        mysql = new DataSourceConfig().dataSource(
                TestEnv.guard("mysql", mysqlUrl, MYSQL.getUsername(), MYSQL.getPassword(), storageRoot));
        postgres = new DataSourceConfig().dataSource(
                TestEnv.guard("postgresql", POSTGRES.getJdbcUrl(), POSTGRES.getUsername(),
                        POSTGRES.getPassword(), storageRoot));
        FlywayConfig.createFlyway(mysql, "mysql").migrate();
        FlywayConfig.createFlyway(postgres, "postgresql").migrate();
        DATABASES.add(new Db("mysql", mysql, new SqlSessionTemplate(buildMpFactory(mysql))));
        DATABASES.add(new Db("postgresql", postgres, new SqlSessionTemplate(buildMpFactory(postgres))));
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
    void cleanServices() throws Exception {
        for (Db db : DATABASES) {
            try (Connection connection = db.dataSource().getConnection();
                    Statement statement = connection.createStatement()) {
                statement.executeUpdate("DELETE FROM mcp_service");
            }
        }
    }

    @Test
    void tenantLineInterceptorIsolatesMapperQueries() throws Exception {
        for (Db db : DATABASES) {
            insertService(db.dataSource(), 1, 1, "alpha", "alpha", 0, 0);
            insertService(db.dataSource(), 2, 2, "beta", "beta", 0, 0);

            List<ServiceTestEntity> rows = inTenant(1, () -> db.template().getMapper(ServiceTestMapper.class)
                    .selectList(null));
            assertThat(rows).extracting(ServiceTestEntity::getId).containsExactly(1L);
            assertThat(rows).allMatch(row -> row.getTenantId() == 1L);
        }
    }

    @Test
    void softDeleteFiltersSelectsAndOnlyTargetsLiveRows() throws Exception {
        for (Db db : DATABASES) {
            ServiceTestMapper mapper = db.template().getMapper(ServiceTestMapper.class);
            insertService(db.dataSource(), 2001, 1, "Reuse", "reuse", 0, 0);
            insertService(db.dataSource(), 2002, 1, "Shadow", "shadow", 0, 0);

            assertThat(inTenant(1, () -> mapper.selectList(null)))
                    .extracting(ServiceTestEntity::getId)
                    .containsExactlyInAnyOrder(2001L, 2002L);

            assertThat(inTenant(1, () -> mapper.softDelete(2001))).isEqualTo(1);
            assertThat(inTenant(1, () -> mapper.softDelete(2001))).isZero();
            assertThat(inTenant(1, () -> mapper.selectList(null)))
                    .extracting(ServiceTestEntity::getId)
                    .containsExactly(2002L);

            insertService(db.dataSource(), 2003, 1, "Reuse", "reuse", 0, 0);
            List<ServiceTestEntity> recreated = inTenant(1, () -> mapper.selectList(
                    new com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<ServiceTestEntity>()
                            .eq("name_norm", "reuse")));
            assertThat(recreated).extracting(ServiceTestEntity::getId).containsExactly(2003L);
        }
    }

    @Test
    void optimisticLockRejectsStaleVersionAndMapsTo40901() throws Exception {
        for (Db db : DATABASES) {
            ServiceTestMapper mapper = db.template().getMapper(ServiceTestMapper.class);
            insertService(db.dataSource(), 3001, 1, "Versioned", "versioned", 2, 0);

            ServiceTestEntity fresh = inTenant(1, () -> mapper.selectById(3001L));
            assertThat(fresh.getVersion()).isEqualTo(2);
            fresh.setName("Versioned-2");
            assertThat(inTenant(1, () -> mapper.updateById(fresh))).isEqualTo(1);
            assertThat(inTenant(1, () -> mapper.selectById(3001L)).getVersion()).isEqualTo(3);

            ServiceTestEntity stale = new ServiceTestEntity();
            stale.setId(3001L);
            stale.setName("Versioned-3");
            stale.setVersion(2);
            assertThatThrownBy(() -> inTenant(1, () -> updateOrConflict(mapper, stale)))
                    .isInstanceOf(BizException.class)
                    .satisfies(ex -> {
                        BizException biz = (BizException) ex;
                        assertThat(biz.errorCode()).isEqualTo(ErrorCode.CONFLICT);
                        assertThat(biz.errorCode().code()).isEqualTo(40901);
                        @SuppressWarnings("unchecked")
                        Map<String, Object> data = (Map<String, Object>) biz.data();
                        ServiceTestEntity current = (ServiceTestEntity) data.get("current");
                        assertThat(current.getVersion()).isEqualTo(3);
                    });
        }
    }

    @Test
    void cleanupSessionBypassesTenantAndSoftDeletePlugins() throws Exception {
        for (Db db : DATABASES) {
            insertService(db.dataSource(), 4001, 1, "live-1", "live-1", 0, 0);
            insertService(db.dataSource(), 4002, 2, "live-2", "live-2", 0, 0);
            insertService(db.dataSource(), 4003, 1, "deleted-1", "deleted-1", 0, 4003);

            SqlSessionFactory cleanupFactory =
                    CleanupSqlSessionFactory.create(db.dataSource(), CleanupProbeMapper.class);
            long count;
            TenantContext.setTenantId(1);
            try (SqlSession session = cleanupFactory.openSession()) {
                count = session.getMapper(CleanupProbeMapper.class).countAllServices();
            } finally {
                TenantContext.clear();
            }
            assertThat(count).isEqualTo(3);
        }
    }

    @Test
    void paginationPluginCountsAndPagesAfterTenantAndSoftDeleteFilters() throws Exception {
        for (Db db : DATABASES) {
            ServiceTestMapper mapper = db.template().getMapper(ServiceTestMapper.class);
            insertService(db.dataSource(), 5001, 1, "p1", "p1", 0, 0);
            insertService(db.dataSource(), 5002, 1, "p2", "p2", 0, 0);
            insertService(db.dataSource(), 5003, 1, "p3", "p3", 0, 0);
            insertService(db.dataSource(), 5004, 2, "p4", "p4", 0, 0);
            insertService(db.dataSource(), 5005, 1, "p5", "p5", 0, 5005);

            var page = inTenant(1, () -> mapper.selectPage(
                    new com.baomidou.mybatisplus.extension.plugins.pagination.Page<>(1, 2), null));
            assertThat(page.getTotal()).isEqualTo(3);
            assertThat(page.getRecords()).hasSize(2);
            assertThat(page.getRecords()).extracting(ServiceTestEntity::getId)
                    .allMatch(id -> List.of(5001L, 5002L, 5003L).contains(id));
            var secondPage = inTenant(1, () -> mapper.selectPage(
                    new com.baomidou.mybatisplus.extension.plugins.pagination.Page<>(2, 2), null));
            assertThat(secondPage.getRecords()).hasSize(1);
        }
    }

    @Test
    void interceptorChainOrderIsDocumented() {
        MybatisPlusInterceptor interceptor = new MybatisPlusConfig().mybatisPlusInterceptor();
        assertThat(interceptor.getInterceptors())
                .extracting(item -> item.getClass().getSimpleName())
                .containsExactly(
                        "TenantLineInnerInterceptor",
                        "SoftDeleteInnerInterceptor",
                        "DynamicTableNameInnerInterceptor",
                        "PaginationInnerInterceptor",
                        "OptimisticLockerInnerInterceptor");
    }

    private static Integer updateOrConflict(ServiceTestMapper mapper, ServiceTestEntity entity) {
        int rows = mapper.updateById(entity);
        if (rows == 0) {
            ServiceTestEntity current = mapper.selectById(entity.getId());
            throw new BizException(
                    ErrorCode.CONFLICT, ErrorCode.CONFLICT.defaultMessage(), Map.of("current", current));
        }
        return rows;
    }

    private static SqlSessionFactory buildMpFactory(HikariDataSource dataSource) throws Exception {
        MybatisSqlSessionFactoryBean factoryBean = new MybatisSqlSessionFactoryBean();
        factoryBean.setDataSource(dataSource);
        MybatisConfiguration configuration = new MybatisConfiguration();
        configuration.setMapUnderscoreToCamelCase(true);
        factoryBean.setConfiguration(configuration);
        GlobalConfig globalConfig = new GlobalConfig();
        globalConfig.setDbConfig(new GlobalConfig.DbConfig().setIdType(IdType.INPUT));
        factoryBean.setGlobalConfig(globalConfig);
        factoryBean.setPlugins(new MybatisPlusConfig().mybatisPlusInterceptor());
        factoryBean.afterPropertiesSet();
        SqlSessionFactory factory = factoryBean.getObject();
        factory.getConfiguration().addMapper(ServiceTestMapper.class);
        return factory;
    }

    private static void insertService(
            HikariDataSource dataSource, long id, long tenantId, String name, String nameNorm,
            int version, long deletedSeq) throws SQLException {
        String sql = """
                INSERT INTO mcp_service (
                    id, tenant_id, name, name_norm, short_name, url_prefix, enabled,
                    created_at, updated_at, version, deleted_seq
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""";
        try (Connection connection = dataSource.getConnection();
                PreparedStatement insert = connection.prepareStatement(sql)) {
            Timestamp now = Timestamp.from(Instant.now());
            insert.setLong(1, id);
            insert.setLong(2, tenantId);
            insert.setString(3, name);
            insert.setString(4, nameNorm);
            insert.setString(5, "p7");
            insert.setString(6, "http://example.test");
            insert.setBoolean(7, true);
            insert.setTimestamp(8, now);
            insert.setTimestamp(9, now);
            insert.setInt(10, version);
            insert.setLong(11, deletedSeq);
            insert.executeUpdate();
        }
    }

    private static <T> T inTenant(long tenantId, Supplier<T> action) {
        TenantContext.setTenantId(tenantId);
        try {
            return action.get();
        } finally {
            TenantContext.clear();
        }
    }
}
