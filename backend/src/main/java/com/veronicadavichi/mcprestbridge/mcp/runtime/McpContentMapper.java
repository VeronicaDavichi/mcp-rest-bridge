package com.veronicadavichi.mcprestbridge.mcp.runtime;

import com.veronicadavichi.mcprestbridge.artifacts.service.ArtifactService.CreatedArtifact;
import com.veronicadavichi.mcprestbridge.auth.TokenCodec;
import com.veronicadavichi.mcprestbridge.modules.tool.dto.ResponseSpecInput;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Maps an upstream HTTP response to MCP content blocks (RT13/RT14) for the
 * effective client version. Blob {@code uri} content is built from the stored
 * artifact via {@link #mapUri(CreatedArtifact, String, boolean)}.
 */
public final class McpContentMapper {

    public static final String AUDIO_MIN_VERSION = "2025-03-26";
    public static final String RESOURCE_LINK_MIN_VERSION = "2025-06-18";
    private static final long MB = 1024L * 1024L;

    private McpContentMapper() {
    }

    public static List<Map<String, Object>> map(
            ResponseSpecInput spec,
            String upstreamContentType,
            byte[] body,
            String effectiveVersion,
            int sizeWarnMb) {
        ResponseSpecInput effectiveSpec = spec == null
                ? new ResponseSpecInput("json", null, null) : spec;
        String type = effectiveSpec.type() == null ? "json" : effectiveSpec.type();
        byte[] bytes = body == null ? new byte[0] : body;
        if ("blob".equals(type)) {
            return mapBlob(effectiveSpec, upstreamContentType, bytes, effectiveVersion, sizeWarnMb);
        }
        String text = new String(bytes, StandardCharsets.UTF_8);
        return List.of(Map.of("type", "text", "text", text));
    }

    private static List<Map<String, Object>> mapBlob(
            ResponseSpecInput spec,
            String upstreamContentType,
            byte[] bytes,
            String effectiveVersion,
            int sizeWarnMb) {
        String mode = spec.mode() == null || spec.mode().isBlank() ? "base64" : spec.mode();
        String mime = mimeOf(upstreamContentType);
        if ("uri".equals(mode)) {
            throw new ToolCallException("blob uri 模式需要先存储产物");
        }
        List<Map<String, Object>> content = new ArrayList<>();
        if (sizeWarnMb > 0 && bytes.length > sizeWarnMb * MB) {
            content.add(Map.of("type", "text", "text",
                    "产物约 " + String.format(Locale.ROOT, "%.1f", bytes.length / (double) MB)
                            + " MB，超过告警阈值 " + sizeWarnMb + " MB"));
        }
        String base64 = Base64.getEncoder().encodeToString(bytes);
        String lowerMime = mime.toLowerCase(Locale.ROOT);
        if (lowerMime.startsWith("image/")) {
            LinkedHashMap<String, Object> block = new LinkedHashMap<>();
            block.put("type", "image");
            block.put("data", base64);
            block.put("mimeType", mime);
            content.add(block);
        } else if (lowerMime.startsWith("audio/") && audioAllowed(effectiveVersion)) {
            LinkedHashMap<String, Object> block = new LinkedHashMap<>();
            block.put("type", "audio");
            block.put("data", base64);
            block.put("mimeType", mime);
            content.add(block);
        } else {
            LinkedHashMap<String, Object> resource = new LinkedHashMap<>();
            resource.put("uri", "artifact://inline/" + TokenCodec.sha256Hex(bytes));
            resource.put("mimeType", mime);
            resource.put("blob", base64);
            LinkedHashMap<String, Object> block = new LinkedHashMap<>();
            block.put("type", "resource");
            block.put("resource", resource);
            content.add(block);
        }
        return content;
    }

    /**
     * URI output: resource_link only for effective >= 2025-06-18 with the file
     * interface enabled; older clients (or disabled dialect) get a text URL.
     */
    public static List<Map<String, Object>> mapUri(
            CreatedArtifact artifact, String effectiveVersion, boolean fileInterfaceEnabled) {
        boolean link = fileInterfaceEnabled
                && effectiveVersion != null
                && effectiveVersion.compareTo(RESOURCE_LINK_MIN_VERSION) >= 0;
        if (!link) {
            return List.of(Map.of("type", "text", "text", artifact.url()));
        }
        LinkedHashMap<String, Object> block = new LinkedHashMap<>();
        block.put("type", "resource_link");
        block.put("uri", artifact.url());
        block.put("name", artifact.fileName());
        block.put("mimeType", artifact.contentType());
        block.put("size", artifact.sizeBytes());
        return List.of(block);
    }

    private static boolean audioAllowed(String effectiveVersion) {
        return effectiveVersion != null && effectiveVersion.compareTo(AUDIO_MIN_VERSION) >= 0;
    }

    private static String mimeOf(String contentType) {
        if (contentType == null || contentType.isBlank()) {
            return "application/octet-stream";
        }
        int semicolon = contentType.indexOf(';');
        String mime = (semicolon >= 0 ? contentType.substring(0, semicolon) : contentType).trim();
        return mime.isEmpty() ? "application/octet-stream" : mime;
    }
}
