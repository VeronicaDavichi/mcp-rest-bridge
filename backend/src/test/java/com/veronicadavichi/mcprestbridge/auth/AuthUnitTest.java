package com.veronicadavichi.mcprestbridge.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.veronicadavichi.mcprestbridge.config.EnvProperties;
import com.veronicadavichi.mcprestbridge.config.StartupGuard;
import com.veronicadavichi.mcprestbridge.modules.config.service.ConfigService;
import com.veronicadavichi.mcprestbridge.support.TestEnv;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

class AuthUnitTest {

    private final PasswordService passwords = new PasswordService();

    @Test
    void passwordPolicyAndTemporaryPassword() {
        assertThat(passwords.validatePolicy("Passw0rd", "password")).isEmpty();
        assertThat(passwords.validatePolicy("short1", "password")).isNotEmpty();
        assertThat(passwords.validatePolicy("abcdefgh", "password")).isNotEmpty();
        assertThat(passwords.validatePolicy("12345678", "password")).isNotEmpty();
        assertThat(passwords.validatePolicy("Pass word1", "password")).isNotEmpty();
        assertThat(passwords.validatePolicy("a".repeat(65), "password")).isNotEmpty();
        assertThat(passwords.validatePolicy(null, "password")).isNotEmpty();

        for (int i = 0; i < 20; i++) {
            String temp = passwords.temporaryPassword();
            assertThat(temp).hasSize(12);
            assertThat(passwords.satisfiesPolicy(temp)).isTrue();
        }
        String hash = passwords.hash("Passw0rd");
        assertThat(hash).startsWith("$2a$12$").isNotEqualTo("Passw0rd");
        assertThat(passwords.matches("Passw0rd", hash)).isTrue();
        assertThat(passwords.matches("Passw0rd!", hash)).isFalse();
        assertThat(passwords.matches("Passw0rd", null)).isFalse();
    }

    @Test
    void apiKeyFormatPrefixHashAndTenantEmbedding() {
        TokenCodec.GeneratedToken first = TokenCodec.generate(1L);
        TokenCodec.GeneratedToken second = TokenCodec.generate(1L);
        assertThat(first.plaintext()).startsWith("mcp_1_").isNotEqualTo(second.plaintext());
        assertThat(first.prefix()).startsWith("mcp_1_").hasSize(10);
        assertThat(first.plaintext()).startsWith(first.prefix().substring(0, 10));
        assertThat(first.hash()).hasSize(64).isEqualTo(TokenCodec.sha256Hex(first.plaintext()));
        assertThat(TokenCodec.tenantIdOf(first.plaintext())).isEqualTo(1L);
        assertThat(first.plaintext()).matches("mcp_[0-9a-z]+_[0-9A-Za-z]+");
        assertThat(TokenCodec.tenantIdOf("mcp_zzz_abc")).isNull();
        assertThat(TokenCodec.tenantIdOf("not-a-key")).isNull();
        assertThat(TokenCodec.tenantIdOf("mcp_1_")).isNull();
        assertThat(TokenCodec.tenantIdOf("mcp_0_1234567890123456")).isNull();
        // Tenant 36 is "10" in base36 and must round-trip.
        TokenCodec.GeneratedToken tenant36 = TokenCodec.generate(36L);
        assertThat(TokenCodec.tenantIdOf(tenant36.plaintext())).isEqualTo(36L);
    }

    @Test
    void jwtRoundTripTamperExpiryAndWrongSecret() {
        StartupGuard guard = mock(StartupGuard.class);
        EnvProperties props = mock(EnvProperties.class);
        when(guard.properties()).thenReturn(props);
        when(props.jwtSecret()).thenReturn(TestEnv.JWT_SECRET);
        ConfigService config = mock(ConfigService.class);
        Clock clock = Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC);
        JwtService jwt = new JwtService(guard, config, clock);
        String token = jwt.issue(7L, 3L, "ADMIN", 60);
        JwtService.Claims claims = jwt.verify(token);
        assertThat(claims).isNotNull();
        assertThat(claims.userId()).isEqualTo(7L);
        assertThat(claims.tenantId()).isEqualTo(3L);
        assertThat(claims.role()).isEqualTo("ADMIN");
        assertThat(claims.expiresAt()).isEqualTo(Instant.parse("2026-01-01T00:00:00Z").getEpochSecond() + 3600);
        assertThat(claims.jti()).isNotBlank();

        // Tamper in the middle of the signature: the final base64url character of
        // a 32-byte HMAC carries padding bits, so flipping it may decode identically.
        int position = token.lastIndexOf('.') + 5;
        char original = token.charAt(position);
        String tampered = token.substring(0, position) + (original == 'A' ? 'B' : 'A')
                + token.substring(position + 1);
        assertThat(jwt.verify(tampered)).isNull();
        assertThat(jwt.verify("garbage")).isNull();
        assertThat(jwt.verify(null)).isNull();
        assertThat(jwt.verify(jwt.issue(7L, 3L, "ADMIN", -1))).isNull();

        EnvProperties otherProps = mock(EnvProperties.class);
        when(otherProps.jwtSecret()).thenReturn("another-secret-that-is-long-enough-000");
        StartupGuard otherGuard = mock(StartupGuard.class);
        when(otherGuard.properties()).thenReturn(otherProps);
        JwtService other = new JwtService(otherGuard, config, clock);
        assertThat(other.verify(token)).isNull();
        assertThat(token.split("\\.")).hasSize(3);
        assertThat(Pattern.matches("[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+", token)).isTrue();
    }
}
