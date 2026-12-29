package com.veronicadavichi.mcprestbridge.common;

import static org.assertj.core.api.Assertions.assertThat;

import com.veronicadavichi.mcprestbridge.config.JacksonConfig;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class SensitiveContractTest {

    private final JsonMapper mapper = JacksonConfig.mapperForTests();

    @Test
    void serializesNonNullSensitiveValuesAsMaskAndPreservesNull() {
        String json = mapper.writeValueAsString(new SecretDto("super-secret", null, "visible"));

        assertThat(json)
                .contains("\"token\":\"***\"")
                .contains("\"missing\":null")
                .contains("\"name\":\"visible\"")
                .doesNotContain("super-secret");
    }

    @Test
    void sensitiveValuesWriteBackContractDistinguishesMaskFromNull() {
        assertThat(SensitiveValues.mask("x")).isEqualTo("***");
        assertThat(SensitiveValues.mask(null)).isNull();
        assertThat(SensitiveValues.isMasked("***")).isTrue();
        assertThat(SensitiveValues.isMasked(null)).isFalse();
        assertThat(SensitiveValues.writeBack("***", "old-value")).isEqualTo("old-value");
        assertThat(SensitiveValues.writeBack("new-value", "old-value")).isEqualTo("new-value");
        assertThat(SensitiveValues.writeBack(null, "old-value")).isNull();
    }

    @Test
    void serializesSensitiveFieldInAClassDtoToo() {
        ClassDto dto = new ClassDto();
        dto.password = "p@ss";
        dto.name = "visible";
        String json = mapper.writeValueAsString(dto);
        assertThat(json).contains("\"password\":\"***\"").contains("\"name\":\"visible\"")
                .doesNotContain("p@ss");
    }

    record SecretDto(@Sensitive String token, @Sensitive String missing, String name) {
    }

    static class ClassDto {
        @Sensitive
        public String password;
        public String name;
    }
}
