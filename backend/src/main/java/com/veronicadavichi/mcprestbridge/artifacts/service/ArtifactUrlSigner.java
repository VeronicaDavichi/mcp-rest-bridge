package com.veronicadavichi.mcprestbridge.artifacts.service;

import com.veronicadavichi.mcprestbridge.config.StartupGuard;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;

/**
 * HMAC-SHA256 signature for artifact download URLs:
 * {@code hex(HMAC(secret, "artifact-url:v1\n{id}\n{tenantId}\n{exp}"))}.
 */
@Component
public class ArtifactUrlSigner {

    private static final String DOMAIN = "artifact-url:v1";
    private final byte[] secret;

    public ArtifactUrlSigner(StartupGuard startupGuard) {
        String raw = startupGuard.properties().jwtSecret();
        this.secret = raw == null ? new byte[0] : raw.getBytes(StandardCharsets.UTF_8);
    }

    public String sign(long artifactId, long tenantId, long expEpochSeconds) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            byte[] digest = mac.doFinal(payload(artifactId, tenantId, expEpochSeconds)
                    .getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (Exception ex) {
            throw new IllegalStateException("Unable to sign artifact URL", ex);
        }
    }

    public boolean verify(long artifactId, long tenantId, long expEpochSeconds, String signature) {
        if (signature == null || !signature.matches("(?i)[0-9a-f]{64}")) {
            return false;
        }
        String expected = sign(artifactId, tenantId, expEpochSeconds);
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.US_ASCII),
                signature.toLowerCase(java.util.Locale.ROOT).getBytes(StandardCharsets.US_ASCII));
    }

    static String payload(long artifactId, long tenantId, long expEpochSeconds) {
        return DOMAIN + "\n" + artifactId + "\n" + tenantId + "\n" + expEpochSeconds;
    }
}
