package com.veronicadavichi.mcprestbridge.mcp.session;

import com.veronicadavichi.mcprestbridge.config.StartupGuard;
import com.veronicadavichi.mcprestbridge.mcp.session.mapper.McpSessionMapper;
import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;

@Configuration
public class McpSessionConfig {

    @Bean
    public McpSessionStore mcpSessionStore(
            StartupGuard startupGuard,
            StringRedisTemplate redis,
            McpSessionMapper mapper,
            Clock clock) {
        return switch (startupGuard.properties().sessionStore()) {
            case "memory" -> new MemoryMcpSessionStore(clock);
            case "db" -> new DbMcpSessionStore(mapper, clock);
            default -> new RedisMcpSessionStore(redis, clock);
        };
    }
}
