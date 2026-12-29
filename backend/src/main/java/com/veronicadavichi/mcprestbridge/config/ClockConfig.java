package com.veronicadavichi.mcprestbridge.config;

import com.veronicadavichi.mcprestbridge.infra.util.ClockGuard;
import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class ClockConfig {

    @Bean
    public ClockGuard clockGuard() {
        return new ClockGuard(Clock.systemUTC());
    }

    /** UTC wall clock for cleanup schedules and short-lived configuration cache TTLs. */
    @Bean
    public Clock clock() {
        return Clock.systemUTC();
    }
}
