package com.veronicadavichi.mcprestbridge.config;

import com.veronicadavichi.mcprestbridge.infra.util.ClockGuard;
import com.veronicadavichi.mcprestbridge.infra.service.SnowflakeIdGenerator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class IdConfig {

    @Bean
    public SnowflakeIdGenerator identifierGenerator(StartupGuard startupGuard, ClockGuard clockGuard) {
        return new SnowflakeIdGenerator(clockGuard, startupGuard.properties().snowflakeWorkerId());
    }
}
