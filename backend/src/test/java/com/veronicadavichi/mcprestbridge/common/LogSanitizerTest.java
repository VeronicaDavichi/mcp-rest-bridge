package com.veronicadavichi.mcprestbridge.common;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class LogSanitizerTest {

    @Test
    void masksAuthorizationCookieJsonSecretsQuerySignaturesAndTokenPrefixes() {
        assertThat(LogSanitizer.sanitize("Authorization: Bearer abc.def.ghi"))
                .isEqualTo("Authorization: Bearer ***");
        assertThat(LogSanitizer.sanitize("Cookie: SESSION=abc; other=def"))
                .isEqualTo("Cookie: ***");
        assertThat(LogSanitizer.sanitize("{\"password\":\"p@ss\",\"value\":\"v-secret\",\"name\":\"ok\"}"))
                .contains("\"password\":\"***\"")
                .contains("\"value\":\"***\"")
                .contains("\"name\":\"ok\"")
                .doesNotContain("p@ss", "v-secret");
        assertThat(LogSanitizer.sanitize("GET /artifacts/1?sig=signature-value&exp=123456"))
                .doesNotContain("signature-value")
                .contains("sig=***");
        assertThat(LogSanitizer.sanitize("sessionId=abc123 token: tok123 mcp_tenant_abcdef agt_tenant_xyz"))
                .doesNotContain("abc123", "tok123", "mcp_tenant_abcdef", "agt_tenant_xyz");
    }

    @Test
    void replacesExplicitlyKnownSecretsBeforePatternRedaction() {
        String message = "upstream rejected custom-credential-value";
        assertThat(LogSanitizer.sanitize(message, "custom-credential-value"))
                .isEqualTo("upstream rejected ***");
        assertThat(LogSanitizer.sanitize("plain message")).isEqualTo("plain message");
        assertThat(LogSanitizer.sanitize((String) null)).isNull();
    }

    @Test
    void sanitizesStackTraceText() {
        String stack = LogSanitizer.sanitizeStackTrace(
                new IllegalStateException("Authorization: Bearer abc.def"));
        assertThat(stack).contains("IllegalStateException").contains("Authorization: Bearer ***")
                .doesNotContain("abc.def");
    }
}
