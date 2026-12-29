package com.veronicadavichi.mcprestbridge.mcp.transport;

import com.veronicadavichi.mcprestbridge.auth.AuthContext;
import com.veronicadavichi.mcprestbridge.auth.AuthContext.Principal;
import com.veronicadavichi.mcprestbridge.config.JacksonConfig;
import com.veronicadavichi.mcprestbridge.infra.context.TenantContext;
import com.veronicadavichi.mcprestbridge.mcp.protocol.McpProtocol;
import com.veronicadavichi.mcprestbridge.mcp.protocol.McpProtocol.Era;
import com.veronicadavichi.mcprestbridge.mcp.protocol.McpDispatcher;
import com.veronicadavichi.mcprestbridge.mcp.protocol.McpRpcException;
import com.veronicadavichi.mcprestbridge.mcp.runtime.McpCancelledException;
import com.veronicadavichi.mcprestbridge.mcp.runtime.McpBundleManager;
import com.veronicadavichi.mcprestbridge.mcp.runtime.TenantMcpBundle;
import com.veronicadavichi.mcprestbridge.mcp.version.NegotiatedVersionService;
import com.veronicadavichi.mcprestbridge.modules.config.service.ConfigService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code /mcp} entry point for form 2 (legacy Streamable HTTP, stateless) and
 * form 3 (2026-07-28 modern, stateless). Form 1 lives on /sse + /messages.
 */
@RestController
public class McpEndpointController {

    private static final Logger log = LoggerFactory.getLogger(McpEndpointController.class);
    private static final JsonMapper JSON = JacksonConfig.mapperForTests();
    private static final int MAX_BODY_BYTES = 16 * 1024 * 1024;

    private final ConfigService configService;
    private final McpBundleManager bundleManager;
    private final McpDispatcher dispatcher;
    private final NegotiatedVersionService negotiatedVersions;

    public McpEndpointController(
            ConfigService configService,
            McpBundleManager bundleManager,
            McpDispatcher dispatcher,
            NegotiatedVersionService negotiatedVersions) {
        this.configService = configService;
        this.bundleManager = bundleManager;
        this.dispatcher = dispatcher;
        this.negotiatedVersions = negotiatedVersions;
    }

    @RequestMapping("/mcp")
    public void handle(HttpServletRequest request, HttpServletResponse response) throws IOException {
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        String httpMethod = request.getMethod();
        log.info("[ROUTER] {} /mcp", httpMethod);
        if (!"POST".equals(httpMethod)) {
            if ("DELETE".equals(httpMethod) && !isModern(request)) {
                response.setStatus(HttpServletResponse.SC_NO_CONTENT);
                return;
            }
            response.setHeader("Allow", "POST");
            response.setStatus(HttpServletResponse.SC_METHOD_NOT_ALLOWED);
            return;
        }
        JsonNode idForError = null;
        boolean modern = isModern(request);
        String effective = null;
        try {
            if (!acceptsBoth(request)) {
                throw new McpRpcException(McpProtocol.INVALID_REQUEST, 400,
                        "Accept must include both application/json and text/event-stream");
            }
            JsonNode body = readBody(request);
            idForError = body.has("id") ? body.get("id") : null;
            if (!body.isObject()) {
                throw new McpRpcException(McpProtocol.INVALID_REQUEST, 400,
                        "Batch requests are not supported; send a single JSON-RPC message");
            }
            JsonNode methodNode = body.get("method");
            if (methodNode == null || !methodNode.isString() || methodNode.asString().isBlank()) {
                throw new McpRpcException(McpProtocol.INVALID_REQUEST, 400,
                        "Invalid Request: method must be a non-empty string");
            }
            String rpcMethod = methodNode.asString();
            boolean isRequest = body.has("id");
            Principal principal = AuthContext.require();
            long tenantId = TenantContext.requireTenantId();
            boolean fileInterface = configService.fileInterfaceEnabled(tenantId);

            if (modern) {
                effective = handleModern(request, response, body, rpcMethod, isRequest, principal, tenantId,
                        fileInterface);
            } else {
                effective = handleLegacy(request, response, body, rpcMethod, isRequest, principal, tenantId,
                        fileInterface);
            }
            if (effective != null) {
                response.setHeader("X-MCP-Effective-Version", effective);
            }
        } catch (McpCancelledException ex) {
            // A cancelled form-2 call must not receive a JSON-RPC response.
            response.setStatus(HttpServletResponse.SC_ACCEPTED);
        } catch (McpRpcException ex) {
            if (effective != null) {
                response.setHeader("X-MCP-Effective-Version", effective);
            }
            writeError(response, idForError, ex);
        } catch (RuntimeException ex) {
            log.error("Unexpected MCP transport failure", ex);
            if (effective != null) {
                response.setHeader("X-MCP-Effective-Version", effective);
            }
            writeError(response, idForError, new McpRpcException(
                    McpProtocol.INTERNAL_ERROR, 500, "Internal error"));
        }
    }

    private String handleLegacy(
            HttpServletRequest request,
            HttpServletResponse response,
            JsonNode body,
            String rpcMethod,
            boolean isRequest,
            Principal principal,
            long tenantId,
            boolean fileInterface) throws IOException {
        String versionHeader = header(request, "MCP-Protocol-Version");
        if (versionHeader != null && !McpProtocol.supportedForm2(versionHeader)) {
            throw new McpRpcException(McpProtocol.INVALID_PARAMS, 400,
                    "Unsupported MCP-Protocol-Version: " + versionHeader);
        }
        String negotiated;
        if (McpProtocol.METHOD_INITIALIZE.equals(rpcMethod)) {
            JsonNode requested = body.path("params").path("protocolVersion");
            negotiated = McpProtocol.form2Negotiated(requested.isString() ? requested.asString() : null);
            if (principal.tokenId() != null) {
                negotiatedVersions.put(principal.tokenId(), tenantId, negotiated);
            }
        } else if (versionHeader != null) {
            negotiated = versionHeader;
            if (principal.tokenId() != null) {
                negotiatedVersions.put(principal.tokenId(), tenantId, negotiated);
            }
        } else {
            negotiated = null;
            if (principal.tokenId() != null) {
                String cached = negotiatedVersions.get(principal.tokenId(), tenantId);
                if (McpProtocol.supportedForm2(cached)) {
                    negotiated = cached;
                }
            }
            if (negotiated == null) {
                negotiated = McpProtocol.FORM2_DEFAULT_VERSION;
            }
        }
        String effective = McpProtocol.effectiveVersion(negotiated, fileInterface);
        log.info("[ROUTER] POST /mcp era=FORM2 method={} negotiated={} effective={}",
                rpcMethod, negotiated, effective);
        TenantMcpBundle bundle = bundleManager.get(tenantId);
        JsonNode responseBody = dispatcher.dispatch(
                Era.FORM2, principal, bundle, negotiated, effective, body);
        if (responseBody == null) {
            response.setStatus(HttpServletResponse.SC_ACCEPTED);
            return effective;
        }
        writeJson(response, 200, responseBody);
        return effective;
    }

    private String handleModern(
            HttpServletRequest request,
            HttpServletResponse response,
            JsonNode body,
            String rpcMethod,
            boolean isRequest,
            Principal principal,
            long tenantId,
            boolean fileInterface) throws IOException {
        JsonNode meta = body.get("_meta");
        if (meta == null || !meta.isObject()) {
            // MCP carries request metadata in params._meta; accept a top-level
            // _meta as well so both envelope readings work.
            meta = body.path("params").get("_meta");
        }
        if (meta == null || !meta.isObject()) {
            throw new McpRpcException(McpProtocol.INVALID_PARAMS, 400,
                    "Invalid params: _meta is required");
        }
        JsonNode metaVersion = meta.get(McpProtocol.META_PROTOCOL_VERSION);
        JsonNode clientCapabilities = meta.get(McpProtocol.META_CLIENT_CAPABILITIES);
        if (metaVersion == null || !metaVersion.isString() || metaVersion.asString().isBlank()
                || clientCapabilities == null || !clientCapabilities.isObject()) {
            throw new McpRpcException(McpProtocol.INVALID_PARAMS, 400,
                    "Invalid params: _meta must contain protocolVersion and clientCapabilities");
        }
        String declaredVersion = metaVersion.asString();
        String headerVersion = header(request, "MCP-Protocol-Version");
        if (headerVersion == null
                || !McpProtocol.decodeHeaderValue(headerVersion).equals(declaredVersion)) {
            throw new McpRpcException(McpProtocol.HEADER_MISMATCH, 400,
                    "MCP-Protocol-Version header is missing or does not match _meta");
        }
        String headerMethod = header(request, "Mcp-Method");
        if (headerMethod == null
                || !McpProtocol.decodeHeaderValue(headerMethod).equals(rpcMethod)) {
            throw new McpRpcException(McpProtocol.HEADER_MISMATCH, 400,
                    "Mcp-Method header is missing or does not match the request method");
        }
        if (McpProtocol.METHOD_TOOLS_CALL.equals(rpcMethod)) {
            JsonNode nameNode = body.path("params").path("name");
            String expectedName = nameNode.isString() ? nameNode.asString() : null;
            String headerName = header(request, "Mcp-Name");
            if (expectedName == null || headerName == null
                    || !McpProtocol.decodeHeaderValue(headerName).equals(expectedName)) {
                throw new McpRpcException(McpProtocol.HEADER_MISMATCH, 400,
                        "Mcp-Name header is missing or does not match params.name");
            }
        }
        if (!McpProtocol.FORM3_VERSION.equals(declaredVersion)) {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("supported", McpProtocol.FORM3_VERSIONS);
            throw new McpRpcException(McpProtocol.UNSUPPORTED_PROTOCOL_VERSION, 400,
                    "Unsupported protocol version: " + declaredVersion, data);
        }
        String effective = McpProtocol.effectiveVersion(
                McpProtocol.FORM3_VERSION, fileInterface);
        log.info("[ROUTER] POST /mcp era=FORM3 method={} negotiated={} effective={}",
                rpcMethod, McpProtocol.FORM3_VERSION, effective);
        if (principal.tokenId() != null) {
            negotiatedVersions.put(principal.tokenId(), tenantId, McpProtocol.FORM3_VERSION);
        }
        TenantMcpBundle bundle = bundleManager.get(tenantId);
        JsonNode responseBody = dispatcher.dispatch(
                Era.FORM3, principal, bundle, McpProtocol.FORM3_VERSION, effective, body);
        if (responseBody == null) {
            response.setStatus(HttpServletResponse.SC_ACCEPTED);
            return effective;
        }
        writeJson(response, 200, responseBody);
        return effective;
    }

    private static JsonNode readBody(HttpServletRequest request) throws IOException {
        byte[] bytes = request.getInputStream().readNBytes(MAX_BODY_BYTES + 1);
        if (bytes.length > MAX_BODY_BYTES) {
            throw new McpRpcException(McpProtocol.INVALID_REQUEST, 400, "Request body is too large");
        }
        String text = new String(bytes, StandardCharsets.UTF_8);
        if (text.isBlank()) {
            throw new McpRpcException(McpProtocol.PARSE_ERROR, 400, "Parse error: empty body");
        }
        try {
            return JSON.readTree(text);
        } catch (RuntimeException ex) {
            throw new McpRpcException(McpProtocol.PARSE_ERROR, 400, "Parse error: invalid JSON");
        }
    }

    private static boolean acceptsBoth(HttpServletRequest request) {
        String accept = String.join(",", Collections.list(request.getHeaders("Accept")))
                .toLowerCase(Locale.ROOT);
        return accept.contains("application/json") && accept.contains("text/event-stream");
    }

    private static boolean isModern(HttpServletRequest request) {
        return request.getHeader("Mcp-Method") != null
                || McpProtocol.FORM3_VERSION.equals(request.getHeader("MCP-Protocol-Version"));
    }

    private static String header(HttpServletRequest request, String name) {
        String value = request.getHeader(name);
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static void writeJson(HttpServletResponse response, int status, JsonNode body) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json; charset=utf-8");
        response.getWriter().write(JSON.writeValueAsString(body));
    }

    private static void writeError(
            HttpServletResponse response, JsonNode id, McpRpcException ex) throws IOException {
        LinkedHashMap<String, Object> error = new LinkedHashMap<>();
        error.put("code", ex.rpcCode());
        error.put("message", ex.getMessage());
        if (ex.data() != null) {
            error.put("data", ex.data());
        }
        LinkedHashMap<String, Object> body = new LinkedHashMap<>();
        body.put("jsonrpc", "2.0");
        body.put("id", id);
        body.put("error", error);
        response.setStatus(ex.httpStatus());
        response.setContentType("application/json; charset=utf-8");
        response.getWriter().write(JSON.writeValueAsString(body));
    }
}
