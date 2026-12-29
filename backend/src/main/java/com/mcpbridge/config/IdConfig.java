package com.mcpbridge.config;

import com.mcpbridge.infra.ClockGuard;
import com.mcpbridge.infra.SnowflakeIdGenerator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class IdConfig {

    @Bean
    public SnowflakeIdGenerator identifierGenerator(StartupGuard startupGuard, ClockGuard clockGuard) {
        return new SnowflakeIdGenerator(clockGuard, startupGuard.properties().snowflakeWorkerId());
    }
}
