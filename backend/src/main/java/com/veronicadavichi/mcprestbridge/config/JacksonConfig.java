package com.veronicadavichi.mcprestbridge.config;

import org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.cfg.DateTimeFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.module.SimpleModule;

@Configuration
public class JacksonConfig {

    private static final SimpleModule ID_MODULE = new SimpleModule("mcp-id-strings")
            .setSerializerModifier(new McpSerializerModifier());

    @Bean
    public JsonMapperBuilderCustomizer mcpJacksonCustomizer() {
        return builder -> builder
                .disable(DateTimeFeature.WRITE_DATES_AS_TIMESTAMPS)
                .addModule(ID_MODULE);
    }

    /** Builds the same mapper without a Spring context, for contract tests. */
    public static JsonMapper mapperForTests() {
        JsonMapper.Builder builder = JsonMapper.builder();
        new JacksonConfig().mcpJacksonCustomizer().customize(builder);
        return builder.build();
    }
}
