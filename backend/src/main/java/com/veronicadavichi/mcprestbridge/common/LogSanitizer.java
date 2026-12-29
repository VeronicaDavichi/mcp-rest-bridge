package com.veronicadavichi.mcprestbridge.common;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.regex.Pattern;

/**
 * Best-effort log redaction for credentials, tokens, cookies, signatures and
 * sensitive JSON keys. Callers must still keep credentials out of log
 * statements in the first place; this is a second line of defence.
 */
public final class LogSanitizer {

    private static final String MASK = SensitiveValues.MASK;

    private static final Pattern AUTH_HEADER = Pattern.compile(
            "(?i)(authorization\\s*[:=]\\s*)(bearer\\s+)?([^\\s,;]+)");
    private static final Pattern COOKIE_HEADER = Pattern.compile(
            "(?i)((?:set-)?cookie\\s*[:=]\\s*)([^\\r\\n]+)");
    private static final Pattern JSON_SECRET = Pattern.compile(
            "(?i)(\"(?:password|passwd|secret|token|accessToken|refreshToken|apiKey|api_key|authorization|cookie|sessionId|session_id|value|clientSecret|jwtSecret)\"\\s*:\\s*)\"[^\"]*\"");
    private static final Pattern KEY_VALUE_SECRET = Pattern.compile(
            "(?i)\\b(password|passwd|secret|token|access_token|refresh_token|api[-_]?key|jwtSecret|sessionId|session_id|value)\\b(\\s*[:=]\\s*)(\"[^\"]*\"|'[^']*'|[^\\s,;&]+)");
    private static final Pattern QUERY_SECRET = Pattern.compile(
            "(?i)([?&](?:sig|signature|exp|token|access_token|refresh_token)=)[^&\\s]+");
    private static final Pattern TOKEN_PREFIX = Pattern.compile("\\b(?:mcp|agt)_[A-Za-z0-9_\\-]+\\b");

    private LogSanitizer() {
    }

    public static String sanitize(String message) {
        if (message == null) {
            return null;
        }
        String sanitized = AUTH_HEADER.matcher(message).replaceAll("$1$2" + MASK);
        sanitized = COOKIE_HEADER.matcher(sanitized).replaceAll("$1" + MASK);
        sanitized = JSON_SECRET.matcher(sanitized).replaceAll("$1\"" + MASK + "\"");
        sanitized = KEY_VALUE_SECRET.matcher(sanitized).replaceAll("$1$2" + MASK);
        sanitized = QUERY_SECRET.matcher(sanitized).replaceAll("$1" + MASK);
        sanitized = TOKEN_PREFIX.matcher(sanitized).replaceAll(MASK);
        return sanitized;
    }

    public static String sanitize(String message, String... knownSecrets) {
        if (message == null) {
            return null;
        }
        String sanitized = message;
        if (knownSecrets != null) {
            for (String secret : knownSecrets) {
                if (secret != null && !secret.isEmpty()) {
                    sanitized = sanitized.replace(secret, MASK);
                }
            }
        }
        return sanitize(sanitized);
    }

    public static String sanitizeStackTrace(Throwable throwable) {
        if (throwable == null) {
            return null;
        }
        StringWriter writer = new StringWriter();
        throwable.printStackTrace(new PrintWriter(writer));
        return sanitize(writer.toString());
    }
}
