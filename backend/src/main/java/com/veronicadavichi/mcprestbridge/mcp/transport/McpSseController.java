package com.veronicadavichi.mcprestbridge.mcp.transport;

import com.veronicadavichi.mcprestbridge.auth.AuthContext;
import com.veronicadavichi.mcprestbridge.auth.AuthContext.Principal;
import com.veronicadavichi.mcprestbridge.config.JacksonConfig;
import com.veronicadavichi.mcprestbridge.mcp.protocol.McpDispatcher;
import com.veronicadavichi.mcprestbridge.mcp.protocol.McpProtocol;
import com.veronicadavichi.mcprestbridge.mcp.protocol.McpProtocol.Era;
import com.veronicadavichi.mcprestbridge.mcp.protocol.McpRpcException;
import com.veronicadavichi.mcprestbridge.mcp.runtime.McpCancelledException;
import com.veronicadavichi.mcprestbridge.mcp.runtime.McpBundleManager;
import com.veronicadavichi.mcprestbridge.mcp.runtime.TenantMcpBundle;
import com.veronicadavichi.mcprestbridge.mcp.session.McpSessionStore;
import com.veronicadavichi.mcprestbridge.mcp.session.SessionRecord;
import com.veronicadavichi.mcprestbridge.mcp.session.SseSession;
import com.veronicadavichi.mcprestbridge.mcp.session.SseSessionRegistry;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Form 1 (HTTP+SSE, 2024-11-05): GET /sse establishes a principal-bound
 * session; POST /messages?sessionId=... always answers 202 for accepted
 * messages and writes JSON-RPC responses to the SSE {@code message} event.
 */
@RestController
public class McpSseController {

    private static final Logger log = LoggerFactory.getLogger(McpSseController.class);
    private static final JsonMapper JSON = JacksonConfig.mapperForTests();
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Base64.Encoder URL_ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final int MAX_BODY_BYTES = 16 * 1024 * 1024;
    private static final int MAX_MISMATCHES = 10;

    private final McpBundleManager bundleManager;
    private final McpSessionStore sessionStore;
    private final SseSessionRegistry registry;
    private final McpDispatcher dispatcher;
    private final Clock clock;

    public McpSseController(
            McpBundleManager bundleManager,
            McpSessionStore sessionStore,
            SseSessionRegistry registry,
            McpDispatcher dispatcher,
            Clock clock) {
        this.bundleManager = bundleManager;
        this.sessionStore = sessionStore;
        this.registry = registry;
        this.dispatcher = dispatcher;
        this.clock = clock;
    }

    @GetMapping(value = "/sse", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter sse(HttpServletRequest request, HttpServletResponse response) throws IOException {
        Principal principal = AuthContext.require();
        Instant now = clock.instant();
        String sessionId = newSessionId();
        log.info("[ROUTER] GET /sse tenantId={} session={}", principal.tenantId(), mask(sessionId));

        response.setHeader("Cache-Control", "no-cache");
        response.setHeader("X-Accel-Buffering", "no");
        response.setHeader("Connection", "keep-alive");

        SessionRecord record = new SessionRecord(
                sessionId,
                principal.tenantId(),
                principal.userId(),
                principal.tokenId() == null ? 0L : principal.tokenId(),
                "SSE",
                McpProtocol.FORM1_VERSION,
                now,
                now,
                now.plus(SessionRecord.TTL));
        TenantMcpBundle bundle = bundleManager.get(principal.tenantId());
        SseEmitter emitter = new SseEmitter(0L);
        SseSession session = new SseSession(record, bundle, emitter);
        emitter.onCompletion(() -> registry.forget(session));
        emitter.onTimeout(() -> registry.forget(session));
        emitter.onError(error -> registry.forget(session));
        sessionStore.save(record);
        registry.register(session);

        // 2024-11-05: the endpoint event data is a URI (relative to the SSE URL),
        // not a "POST ..." command line. SDK 2.1.0 rejects a non-URI value.
        String endpoint = request.getContextPath() + "/messages?sessionId=" + sessionId;
        if (!session.send(SseEmitter.event().name("endpoint").data(endpoint))) {
            registry.forget(session);
        }
        return emitter;
    }

    @PostMapping("/messages")
    public void messages(
            @RequestParam(value = "sessionId", required = false) String sessionId,
            HttpServletRequest request,
            HttpServletResponse response) throws IOException {
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        Principal principal = AuthContext.require();
        if (sessionId == null || sessionId.isBlank()) {
            log.info("[ROUTER] POST /messages rejected reason=missing-session");
            writeError(response, 404, McpProtocol.SESSION_NOT_FOUND, "Session not found");
            return;
        }
        log.info("[ROUTER] POST /messages session={}", mask(sessionId));
        SseSession session = registry.get(sessionId);
        Instant now = clock.instant();
        if (session == null || session.closed() || session.record().expired(now)) {
            if (session != null) {
                registry.terminate(session, "expired");
            }
            writeError(response, 404, McpProtocol.SESSION_NOT_FOUND, "Session not found");
            return;
        }
        SessionRecord record = session.record();
        long requestTokenId = principal.tokenId() == null ? 0L : principal.tokenId();
        boolean mismatch = principal.tenantId() != record.tenantId()
                || requestTokenId != record.tokenId()
                || (record.userId() > 0 && record.userId() != principal.userId());
        if (mismatch) {
            int count = session.incrementMismatch();
            log.warn("A1 subject mismatch on /messages (count={}, tenantId={}, tokenId={}, session={})",
                    count, principal.tenantId(), requestTokenId, mask(sessionId));
            if (count >= MAX_MISMATCHES) {
                registry.terminate(session, "a1-mismatch");
            }
            writeError(response, 404, McpProtocol.SESSION_NOT_FOUND, "Session not found");
            return;
        }
        session.resetMismatch();
        session.touch(now);
        sessionStore.save(session.record());

        JsonNode body;
        try {
            byte[] bytes = request.getInputStream().readNBytes(MAX_BODY_BYTES + 1);
            if (bytes.length > MAX_BODY_BYTES) {
                throw new McpRpcException(McpProtocol.INVALID_REQUEST, 400, "Request body is too large");
            }
            String text = new String(bytes, StandardCharsets.UTF_8);
            if (text.isBlank()) {
                throw new McpRpcException(McpProtocol.PARSE_ERROR, 400, "Parse error: empty body");
            }
            try {
                body = JSON.readTree(text);
            } catch (RuntimeException ex) {
                throw new McpRpcException(McpProtocol.PARSE_ERROR, 400, "Parse error: invalid JSON");
            }
            if (body == null || !body.isObject()) {
                throw new McpRpcException(McpProtocol.INVALID_REQUEST, 400,
                        "Batch requests are not supported; send a single JSON-RPC message");
            }
            JsonNode methodNode = body.get("method");
            if (methodNode == null || !methodNode.isString() || methodNode.asString().isBlank()) {
                throw new McpRpcException(McpProtocol.INVALID_REQUEST, 400,
                        "Invalid Request: method must be a non-empty string");
            }
            JsonNode responseBody = dispatcher.dispatch(
                    Era.FORM1, principal, session.bundle(), McpProtocol.FORM1_VERSION,
                    McpProtocol.FORM1_VERSION, body);
            if (responseBody == null) {
                response.setStatus(HttpServletResponse.SC_ACCEPTED);
                return;
            }
            boolean sent = session.send(SseEmitter.event()
                    .name("message")
                    .data(JSON.writeValueAsString(responseBody)));
            if (!sent) {
                registry.terminate(session, "write-failed");
            }
            response.setStatus(HttpServletResponse.SC_ACCEPTED);
        } catch (McpCancelledException ex) {
            // Cancelled calls do not send a response and do not write to the SSE stream.
            response.setStatus(HttpServletResponse.SC_ACCEPTED);
        } catch (McpRpcException ex) {
            writeRpcError(response, ex);
        }
    }

    private String newSessionId() {
        for (int attempt = 0; attempt < 5; attempt++) {
            byte[] bytes = new byte[24];
            RANDOM.nextBytes(bytes);
            String id = URL_ENCODER.encodeToString(bytes);
            if (registry.get(id) == null) {
                return id;
            }
        }
        throw new IllegalStateException("Unable to allocate a unique SSE session id");
    }

    private static String mask(String sessionId) {
        if (sessionId == null) {
            return "***";
        }
        return sessionId.length() <= 4 ? "***" : sessionId.substring(0, 4) + "***";
    }

    private static void writeError(HttpServletResponse response, int httpStatus, int code, String message)
            throws IOException {
        LinkedHashMap<String, Object> error = new LinkedHashMap<>();
        error.put("code", code);
        error.put("message", message);
        LinkedHashMap<String, Object> body = new LinkedHashMap<>();
        body.put("jsonrpc", "2.0");
        body.put("id", null);
        body.put("error", error);
        response.setStatus(httpStatus);
        response.setContentType("application/json; charset=utf-8");
        response.getWriter().write(JSON.writeValueAsString(body));
    }

    private static void writeRpcError(HttpServletResponse response, McpRpcException ex) throws IOException {
        LinkedHashMap<String, Object> error = new LinkedHashMap<>();
        error.put("code", ex.rpcCode());
        error.put("message", ex.getMessage());
        if (ex.data() != null) {
            error.put("data", ex.data());
        }
        LinkedHashMap<String, Object> body = new LinkedHashMap<>();
        body.put("jsonrpc", "2.0");
        body.put("id", null);
        body.put("error", error);
        response.setStatus(ex.httpStatus());
        response.setContentType("application/json; charset=utf-8");
        response.getWriter().write(JSON.writeValueAsString(body));
    }
}
