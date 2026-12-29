package com.veronicadavichi.mcprestbridge.auth;

import java.math.BigInteger;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.nio.charset.StandardCharsets;

/**
 * Token formats: data-plane api-key {@code mcp_<tenantId base36>_<base62(32B)>}
 * and admin-MCP agent token {@code agt_<tenantId base36>_<base62(32B)>}.
 */
public final class TokenCodec {

    private static final char[] BASE62 =
            "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz".toCharArray();
    private static final SecureRandom RANDOM = new SecureRandom();

    private TokenCodec() {
    }

    public record GeneratedToken(String plaintext, String prefix, String hash) {
    }

    public static GeneratedToken generate(long tenantId) {
        return generate(tenantId, "mcp");
    }

    public static GeneratedToken generateAgent(long tenantId) {
        return generate(tenantId, "agt");
    }

    private static GeneratedToken generate(long tenantId, String scheme) {
        if (tenantId <= 0) {
            throw new IllegalArgumentException("tenantId must be positive");
        }
        String tenantPart = Long.toString(tenantId, 36);
        String randomPart = base62(randomBytes(32));
        String plaintext = scheme + "_" + tenantPart + "_" + randomPart;
        String prefix = scheme + "_" + tenantPart + "_" + randomPart.substring(0, 4);
        return new GeneratedToken(plaintext, prefix, sha256Hex(plaintext));
    }

    public static boolean isAgentToken(String token) {
        return token != null && token.startsWith("agt_");
    }

    /** Returns the embedded tenant id, or null when the token is malformed. */
    public static Long tenantIdOf(String token) {
        if (token == null || !(token.startsWith("mcp_") || token.startsWith("agt_"))) {
            return null;
        }
        int separator = token.indexOf('_', 4);
        if (separator <= 4 || separator == token.length() - 1) {
            return null;
        }
        String tenantPart = token.substring(4, separator);
        String randomPart = token.substring(separator + 1);
        if (randomPart.length() < 16) {
            return null;
        }
        try {
            long tenantId = Long.parseLong(tenantPart, 36);
            return tenantId > 0 ? tenantId : null;
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    public static String sha256Hex(String value) {
        return sha256Hex(value.getBytes(StandardCharsets.UTF_8));
    }

    public static String sha256Hex(byte[] value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value);
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                hex.append(Character.forDigit((b >> 4) & 0xf, 16));
                hex.append(Character.forDigit(b & 0xf, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private static byte[] randomBytes(int length) {
        byte[] bytes = new byte[length];
        RANDOM.nextBytes(bytes);
        return bytes;
    }

    private static String base62(byte[] bytes) {
        BigInteger value = new BigInteger(1, bytes);
        BigInteger base = BigInteger.valueOf(62);
        StringBuilder out = new StringBuilder();
        while (value.signum() > 0) {
            BigInteger[] divmod = value.divideAndRemainder(base);
            out.append(BASE62[divmod[1].intValue()]);
            value = divmod[0];
        }
        // Leading zero bytes would otherwise be dropped; encode them as '0'.
        for (byte b : bytes) {
            if (b != 0) {
                break;
            }
            out.append('0');
        }
        return out.reverse().toString();
    }
}
