package com.veronicadavichi.mcprestbridge.db;

import static org.assertj.core.api.Assertions.assertThat;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.config.GlobalConfig;
import com.veronicadavichi.mcprestbridge.config.AsyncConfig;
import com.veronicadavichi.mcprestbridge.config.DataSourceConfig;
import com.veronicadavichi.mcprestbridge.config.FlywayConfig;
import com.veronicadavichi.mcprestbridge.config.MybatisPlusConfig;
import com.veronicadavichi.mcprestbridge.infra.context.TenantContext;
import com.veronicadavichi.mcprestbridge.support.TestEnv;
import com.baomidou.mybatisplus.spring.MybatisSqlSessionFactoryBean;
import com.zaxxer.hikari.HikariDataSource;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class AsyncTenantContractTest {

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
        Path storageRoot = Files.createTempDirectory("mcp-async-test");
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
    void cleanTags() {
        TenantContext.clear();
        for (Db db : DATABASES) {
            new JdbcTemplate(db.dataSource()).update("DELETE FROM mcp_tag");
        }
    }

    @Test
    void asyncTasksWriteToTheirExplicitTenantWithoutInheritingRequestContext() throws Exception {
        for (Db db : DATABASES) {
            ThreadPoolTaskExecutor executor = new AsyncConfig().mcpAsync();
            executor.initialize();
            TagTestMapper mapper = db.template().getMapper(TagTestMapper.class);
            AtomicReference<Long> seenBefore1 = new AtomicReference<>(-1L);
            AtomicReference<Long> seenBefore2 = new AtomicReference<>(-1L);
            AtomicReference<Long> seenAfter1 = new AtomicReference<>(-1L);
            try {
                TenantContext.setTenantId(99L);
                Future<?> first = executor.submit(() -> {
                    seenBefore1.set(TenantContext.getTenantId());
                    TenantContext.runAs(1L, () -> mapper.insert(tag(71001L, "async-tenant-1")));
                    seenAfter1.set(TenantContext.getTenantId());
                });
                Future<?> second = executor.submit(() -> {
                    seenBefore2.set(TenantContext.getTenantId());
                    TenantContext.runAs(2L, () -> mapper.insert(tag(71002L, "async-tenant-2")));
                });
                first.get(10, TimeUnit.SECONDS);
                second.get(10, TimeUnit.SECONDS);
            } finally {
                TenantContext.clear();
                executor.shutdown();
            }

            assertThat(seenBefore1.get()).as(db.name() + " task 1 must not inherit TenantContext").isNull();
            assertThat(seenBefore2.get()).as(db.name() + " task 2 must not inherit TenantContext").isNull();
            assertThat(seenAfter1.get()).as(db.name() + " explicit tenant restored to empty").isNull();
            List<java.util.Map<String, Object>> rows = new JdbcTemplate(db.dataSource()).queryForList(
                    "SELECT id, tenant_id FROM mcp_tag ORDER BY id");
            assertThat(rows).hasSize(2);
            assertThat(((Number) rows.get(0).get("tenant_id")).longValue()).isEqualTo(1L);
            assertThat(((Number) rows.get(1).get("tenant_id")).longValue()).isEqualTo(2L);
        }
    }

    private static TagTestEntity tag(long id, String name) {
        Instant now = Instant.now();
        TagTestEntity tag = new TagTestEntity();
        tag.setId(id);
        tag.setName(name);
        tag.setNameNorm(name);
        tag.setColor("#1677FF");
        tag.setCreatedAt(now);
        tag.setUpdatedAt(now);
        return tag;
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
        factory.getConfiguration().addMapper(TagTestMapper.class);
        return factory;
    }
}
