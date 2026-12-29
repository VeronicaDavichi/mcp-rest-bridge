package com.veronicadavichi.mcprestbridge.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.veronicadavichi.mcprestbridge.common.PageResult;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class JacksonContractTest {

    private final JsonMapper mapper = JacksonConfig.mapperForTests();

    @Test
    void serializesScalarIdPropertiesAsStringsAndOtherNumbersAsNumbers() {
        Sample sample = new Sample(123L, 456L, 10L, 7L, Instant.parse("2026-12-28T11:00:00Z"), "demo");

        String json = mapper.writeValueAsString(sample);

        assertThat(json)
                .contains("\"id\":\"123\"")
                .contains("\"targetId\":\"456\"")
                .contains("\"total\":10")
                .contains("\"count\":7")
                .contains("\"createdAt\":\"2026-12-28T11:00:00Z\"");
    }

    @Test
    void keepsPageTotalNumericWhileSerializingRowIdsAsStrings() {
        PageResult<Sample> page = new PageResult<>(
                List.of(new Sample(9L, 1L, 0L, 0L, Instant.EPOCH, "row")), 42L, 1, 10);

        String json = mapper.writeValueAsString(page);

        assertThat(json).contains("\"id\":\"9\"").contains("\"total\":42").contains("\"page\":1");
        assertThat(json).contains("\"createdAt\":\"1970-01-01T00:00:00Z\"");
    }

    @Test
    void serializesNullIdAsNull() {
        Sample sample = new Sample(null, null, 0L, 0L, null, null);
        assertThat(mapper.writeValueAsString(sample)).contains("\"id\":null").contains("\"targetId\":null");
    }

    record Sample(
            Long id,
            Long targetId,
            long total,
            Long count,
            Instant createdAt,
            String name) {
    }
}
