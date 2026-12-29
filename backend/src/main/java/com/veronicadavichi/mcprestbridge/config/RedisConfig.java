package com.veronicadavichi.mcprestbridge.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisPassword;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;

@Configuration
public class RedisConfig {

    @Bean
    public LettuceConnectionFactory redisConnectionFactory(StartupGuard startupGuard) {
        EnvProperties p = startupGuard.properties();
        RedisStandaloneConfiguration configuration =
                new RedisStandaloneConfiguration(p.redisHost(), p.redisPort());
        if (p.redisPassword() != null) {
            configuration.setPassword(RedisPassword.of(p.redisPassword()));
        }
        configuration.setDatabase(p.redisDb());
        return new LettuceConnectionFactory(configuration);
    }
}
