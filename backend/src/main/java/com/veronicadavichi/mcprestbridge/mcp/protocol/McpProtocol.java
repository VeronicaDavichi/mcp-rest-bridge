package com.veronicadavichi.mcprestbridge.mcp.protocol;

import java.util.List;

/** Protocol constants shared by the three transport forms (006 M1~M18). */
public final class McpProtocol {

    public static final String FORM1_VERSION = "2024-11-05";
    public static final List<String> FORM2_VERSIONS = List.of("2025-03-26", "2025-06-18", "2025-11-25");
    public static final String FORM2_DEFAULT_VERSION = "2025-03-26";
    public static final String FORM3_VERSION = "2026-07-28";
    public static final List<String> FORM3_VERSIONS = List.of(FORM3_VERSION);
    public static final String FILE_CAP_VERSION = "2025-06-18";
    public static final String LEGACY_CAP_VERSION = "2025-03-26";

    public static final String SERVER_NAME = "mcp-rest-bridge";
    public static final String SERVER_VERSION = "0.1.0";
    public static final String INSTRUCTIONS =
            "MCP REST Bridge. Call the listed tools to invoke configured REST APIs. "
                    + "Tool visibility depends on your API key scope. Tool lists are live; "
                    + "capabilities are fixed after initialize.";
    public static final long TTL_MS = 60_000L;
    public static final String CACHE_SCOPE = "private";

    public static final String META_PROTOCOL_VERSION = "io.modelcontextprotocol/protocolVersion";
    public static final String META_CLIENT_CAPABILITIES = "io.modelcontextprotocol/clientCapabilities";
    public static final String META_CLIENT_INFO = "io.modelcontextprotocol/clientInfo";
    public static final String META_SERVER_INFO = "io.modelcontextprotocol/serverInfo";

    public static final String METHOD_INITIALIZE = "initialize";
    public static final String METHOD_INITIALIZED = "notifications/initialized";
    public static final String METHOD_PING = "ping";
    public static final String METHOD_LOGGING_SET_LEVEL = "logging/setLevel";
    public static final String METHOD_TOOLS_LIST = "tools/list";
    public static final String METHOD_TOOLS_CALL = "tools/call";
    public static final String METHOD_CANCELLED = "notifications/cancelled";
    public static final String METHOD_SERVER_DISCOVER = "server/discover";

    // JSON-RPC / specification error codes (M17).
    public static final int PARSE_ERROR = -32700;
    public static final int INVALID_REQUEST = -32600;
    public static final int METHOD_NOT_FOUND = -32601;
    public static final int INVALID_PARAMS = -32602;
    public static final int INTERNAL_ERROR = -32603;
    public static final int UNAUTHORIZED = -32001;
    public static final int FORBIDDEN = -32003;
    public static final int SESSION_NOT_FOUND = -32004;
    public static final int HEADER_MISMATCH = -32020;
    public static final int MISSING_CLIENT_CAPABILITY = -32021;
    public static final int UNSUPPORTED_PROTOCOL_VERSION = -32022;

    public enum Era {
        FORM1,
        FORM2,
        FORM3
    }

    private McpProtocol() {
    }

    public static boolean supportedForm2(String version) {
        return version != null && FORM2_VERSIONS.contains(version);
    }

    /**
     * effective = min(negotiated, dialect cap); the cap is 2025-06-18 when the
     * file interface is enabled and 2025-03-26 otherwise (M13).
     */
    public static String effectiveVersion(String negotiatedVersion, boolean fileInterfaceEnabled) {
        if (negotiatedVersion == null) {
            return LEGACY_CAP_VERSION;
        }
        if (FORM1_VERSION.equals(negotiatedVersion)) {
            return FORM1_VERSION;
        }
        String cap = fileInterfaceEnabled ? FILE_CAP_VERSION : LEGACY_CAP_VERSION;
        return negotiatedVersion.compareTo(cap) <= 0 ? negotiatedVersion : cap;
    }

    public static String form2Negotiated(String requested) {
        return supportedForm2(requested) ? requested : FORM2_DEFAULT_VERSION;
    }

    /** Decodes {@code =?base64?<b64>?=} header values; other values are returned verbatim. */
    public static String decodeHeaderValue(String raw) {
        if (raw == null) {
            return null;
        }
        if (raw.startsWith("=?base64?") && raw.endsWith("?=") && raw.length() >= 12) {
            try {
                byte[] bytes = java.util.Base64.getDecoder().decode(raw.substring(9, raw.length() - 2));
                return new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
            } catch (IllegalArgumentException ex) {
                return raw;
            }
        }
        return raw;
    }
}
