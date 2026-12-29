package com.veronicadavichi.mcprestbridge.artifacts.util;

import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** File-name and content-header helpers shared by artifact output and URL input. */
public final class ArtifactFileNames {

    private static final Pattern STAR = Pattern.compile(
            "(?i)filename\\*\\s*=\\s*(?:utf-8|iso-8859-1)''([^;]+)");
    private static final Pattern QUOTED = Pattern.compile(
            "(?i)filename\\s*=\\s*\"((?:[^\"\\\\]|\\\\.)*)\"");
    private static final Pattern BARE = Pattern.compile("(?i)filename\\s*=\\s*([^;\\s]+)");
    private static final Pattern CONTROL = Pattern.compile("[\\p{Cntrl}]");

    private ArtifactFileNames() {
    }

    public static String sanitizeFileName(String raw, String fallback) {
        if (raw == null) {
            return fallback;
        }
        String name = raw;
        int slash = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        if (slash >= 0) {
            name = name.substring(slash + 1);
        }
        name = CONTROL.matcher(name).replaceAll("").trim();
        if (name.length() > 255) {
            name = name.substring(0, 255);
        }
        if (name.isEmpty() || ".".equals(name) || "..".equals(name)) {
            return fallback;
        }
        return name;
    }

    public static String fromContentDisposition(String header) {
        if (header == null || header.isBlank()) {
            return null;
        }
        Matcher star = STAR.matcher(header);
        if (star.find()) {
            return percentDecode(star.group(1).trim().replace("\"", ""));
        }
        Matcher quoted = QUOTED.matcher(header);
        if (quoted.find()) {
            return quoted.group(1).replace("\\\"", "\"").replace("\\\\", "\\");
        }
        Matcher bare = BARE.matcher(header);
        if (bare.find()) {
            return bare.group(1).trim();
        }
        return null;
    }

    public static String contentDispositionHeader(String fileName) {
        String safe = sanitizeFileName(fileName, "artifact.bin");
        String ascii = safe.replaceAll("[^\\x20-\\x7E]", "_")
                .replace("\"", "'").replace("\\", "_");
        String encoded = URLEncoder.encode(safe, StandardCharsets.UTF_8)
                .replace("+", "%20");
        return "attachment; filename=\"" + ascii + "\"; filename*=UTF-8''" + encoded;
    }

    public static String contentType(String raw) {
        if (raw == null || raw.isBlank()) {
            return "application/octet-stream";
        }
        int semicolon = raw.indexOf(';');
        String mime = (semicolon >= 0 ? raw.substring(0, semicolon) : raw).trim();
        if (mime.isEmpty()) {
            return "application/octet-stream";
        }
        return mime.length() > 100 ? mime.substring(0, 100) : mime;
    }

    public static String extensionOrFallback(String fileName) {
        int dot = fileName.lastIndexOf('.');
        return dot > 0 && dot < fileName.length() - 1 ? fileName.substring(dot + 1) : "bin";
    }

    private static String percentDecode(String value) {
        try {
            return URLDecoder.decode(value.replace("+", "%2B"), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException ex) {
            return value;
        }
    }

    public static String lower(String value) {
        return value == null ? null : value.toLowerCase(Locale.ROOT);
    }
}
