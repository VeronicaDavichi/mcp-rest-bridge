package com.veronicadavichi.mcprestbridge.auth;

import com.veronicadavichi.mcprestbridge.config.JacksonConfig;
import com.veronicadavichi.mcprestbridge.config.StartupGuard;
import com.veronicadavichi.mcprestbridge.modules.config.service.ConfigService;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Self-contained HS256 JWT (U1). No blacklist: revocation relies on the
 * 60-second user-status cache and the {@code exp} claim.
 */
@Service
public class JwtService {

    public record Claims(long userId, long tenantId, String role, long issuedAt, long expiresAt, String jti) {
    }

    private static final String HEADER = "{\"alg\":\"HS256\",\"typ\":\"JWT\"}";
    private static final JsonMapper JSON = JacksonConfig.mapperForTests();
    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder DECODER = Base64.getUrlDecoder();

    private final byte[] secret;
    private final ConfigService configService;
    private final Clock clock;

    public JwtService(StartupGuard startupGuard, ConfigService configService, Clock clock) {
        String rawSecret = startupGuard.properties().jwtSecret();
        if (rawSecret == null || rawSecret.length() < 32) {
            throw new IllegalStateException("MCP_JWT_SECRET must be at least 32 characters");
        }
        this.secret = rawSecret.getBytes(StandardCharsets.UTF_8);
        this.configService = configService;
        this.clock = clock;
    }

    public int ttlMinutes(long tenantId) {
        return configService.consoleJwtTtlMinutes(tenantId);
    }

    /** Issues a token using the tenant's effective console TTL. */
    public String issue(long userId, long tenantId, String role) {
        return issue(userId, tenantId, role, ttlMinutes(tenantId));
    }

    public String issue(long userId, long tenantId, String role, int ttlMinutes) {
        long now = clock.instant().getEpochSecond();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("sub", Long.toString(userId));
        payload.put("tid", tenantId);
        payload.put("role", role);
        payload.put("iat", now);
        payload.put("exp", now + ttlMinutes * 60L);
        payload.put("jti", UUID.randomUUID().toString());
        try {
            String headerPart = ENCODER.encodeToString(HEADER.getBytes(StandardCharsets.UTF_8));
            String payloadPart = ENCODER.encodeToString(
                    JSON.writeValueAsString(payload).getBytes(StandardCharsets.UTF_8));
            String signingInput = headerPart + "." + payloadPart;
            return signingInput + "." + ENCODER.encodeToString(sign(signingInput));
        } catch (RuntimeException ex) {
            throw new IllegalStateException("Unable to issue JWT", ex);
        }
    }

    /** Returns claims when the signature and expiry are valid, otherwise null. */
    public Claims verify(String token) {
        if (token == null || token.isBlank()) {
            return null;
        }
        String[] parts = token.split("\\.", -1);
        if (parts.length != 3) {
            return null;
        }
        try {
            byte[] expected = sign(parts[0] + "." + parts[1]);
            byte[] actual = DECODER.decode(parts[2]);
            if (!MessageDigest.isEqual(expected, actual)) {
                return null;
            }
            JsonNode header = JSON.readTree(new String(DECODER.decode(parts[0]), StandardCharsets.UTF_8));
            JsonNode alg = header.path("alg");
            if (!alg.isString() || !"HS256".equals(alg.asString())) {
                return null;
            }
            JsonNode payload = JSON.readTree(new String(DECODER.decode(parts[1]), StandardCharsets.UTF_8));
            long userId;
            long tenantId;
            try {
                userId = Long.parseLong(numberOrText(payload, "sub"));
                tenantId = Long.parseLong(numberOrText(payload, "tid"));
            } catch (NumberFormatException ex) {
                return null;
            }
            long exp = number(payload, "exp");
            long iat = number(payload, "iat");
            String role = text(payload, "role");
            String jti = text(payload, "jti");
            if (userId <= 0 || tenantId <= 0 || role.isBlank() || jti.isBlank()) {
                return null;
            }
            if (exp <= clock.instant().getEpochSecond() || iat <= 0) {
                return null;
            }
            return new Claims(userId, tenantId, role, iat, exp, jti);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private byte[] sign(String signingInput) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            return mac.doFinal(signingInput.getBytes(StandardCharsets.UTF_8));
        } catch (Exception ex) {
            throw new IllegalStateException("HS256 signing failed", ex);
        }
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isString() ? value.asString() : "";
    }

    private static long number(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isNumber() ? value.asLong() : 0L;
    }

    private static String numberOrText(JsonNode node, String field) {
        JsonNode value = node.path(field);
        if (value.isNumber()) {
            return Long.toString(value.asLong());
        }
        return value.isString() ? value.asString() : "";
    }
}
