package com.veronicadavichi.mcprestbridge.infra.config;

import javax.sql.DataSource;
import org.apache.ibatis.session.SqlSessionFactory;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import com.veronicadavichi.mcprestbridge.infra.mapper.CleanupMapper;

/**
 * Builds the deliberately plugin-free MyBatis session used by cross-tenant
 * cleanup and maintenance probes. Never add tenant or soft-delete plugins here.
 */
public final class CleanupSqlSessionFactory {

    private CleanupSqlSessionFactory() {
    }

    public static SqlSessionFactory create(DataSource dataSource, Class<?>... mapperTypes) {
        try {
            SqlSessionFactoryBean factoryBean = new SqlSessionFactoryBean();
            factoryBean.setDataSource(dataSource);
            factoryBean.setMapperLocations(new PathMatchingResourcePatternResolver()
                    .getResources("classpath*:mapper/CleanupMapper.xml"));
            factoryBean.afterPropertiesSet();
            SqlSessionFactory factory = factoryBean.getObject();
            if (factory == null) {
                throw new IllegalStateException("Cleanup SqlSessionFactory was not created");
            }
            if (mapperTypes != null) {
                for (Class<?> mapperType : mapperTypes) {
                    if (!factory.getConfiguration().hasMapper(mapperType)) {
                        factory.getConfiguration().addMapper(mapperType);
                    }
                }
            }
            return factory;
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to build cleanup SqlSessionFactory", ex);
        }
    }
}
