package com.veronicadavichi.mcprestbridge.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.veronicadavichi.mcprestbridge.config.JacksonConfig;
import com.veronicadavichi.mcprestbridge.infra.service.AuditBatchWriter;
import com.veronicadavichi.mcprestbridge.modules.config.service.ConfigService;
import com.veronicadavichi.mcprestbridge.support.AbstractIntegrationTest;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 007 tools/call runtime end-to-end against a local JDK HttpServer upstream:
 * argument validation, service-auth injection, JSON/formData/BLOB requests,
 * failure/timeout/redirect handling, content-block mapping and audit.
 */
class McpToolRuntimeIntegrationTest extends AbstractIntegrationTest {

    private static final JsonMapper JSON = JacksonConfig.mapperForTests();
    private static final String ACCEPT_BOTH = "application/json, text/event-stream";

    private static HttpServer upstream;
    private static int upstreamPort;
    private static final List<Captured> REQUESTS = new CopyOnWriteArrayList<>();
    private static volatile Responder responder = request -> new Response(
            200, "application/json", "{\"ok\":true}".getBytes(StandardCharsets.UTF_8), 0, Map.of());

    @Autowired
    private AuditBatchWriter auditBatchWriter;

    @Autowired
    private ConfigService configService;

    record Captured(String method, String rawPath, String rawQuery, Map<String, List<String>> headers, byte[] body) {
        String header(String name) {
            for (Map.Entry<String, List<String>> entry : headers.entrySet()) {
                if (entry.getKey().equalsIgnoreCase(name) && !entry.getValue().isEmpty()) {
                    return entry.getValue().get(0);
                }
            }
            return null;
        }

        String bodyText() {
            return new String(body, StandardCharsets.UTF_8);
        }
    }

    record Response(int status, String contentType, byte[] body, long delayMs, Map<String, String> headers) {
    }

    @FunctionalInterface
    interface Responder {
        Response respond(Captured request);
    }

    @BeforeAll
    static void startUpstream() throws IOException {
        upstream = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        upstream.createContext("/", exchange -> {
            byte[] body = exchange.getRequestBody().readAllBytes();
            Captured captured = new Captured(
                    exchange.getRequestMethod(),
                    exchange.getRequestURI().getRawPath(),
                    exchange.getRequestURI().getRawQuery(),
                    new LinkedHashMap<>(exchange.getRequestHeaders()),
                    body);
            REQUESTS.add(captured);
            Response response = responder.respond(captured);
            try {
                if (response.delayMs() > 0) {
                    Thread.sleep(response.delayMs());
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            writeResponse(exchange, response);
        });
        upstream.setExecutor(Executors.newCachedThreadPool());
        upstream.start();
        upstreamPort = upstream.getAddress().getPort();
    }

    private static void writeResponse(HttpExchange exchange, Response response) throws IOException {
        if (response.contentType() != null) {
            exchange.getResponseHeaders().add("Content-Type", response.contentType());
        }
        response.headers().forEach((name, value) -> exchange.getResponseHeaders().add(name, value));
        exchange.sendResponseHeaders(response.status(), response.body().length == 0 ? -1 : response.body().length);
        if (response.body().length > 0) {
            exchange.getResponseBody().write(response.body());
        }
        exchange.close();
    }

    @AfterAll
    static void stopUpstream() {
        if (upstream != null) {
            upstream.stop(0);
        }
    }

    @BeforeEach
    void clean() {
        auditBatchWriter.flushNow();
        REQUESTS.clear();
        responder = request -> new Response(
                200, "application/json", "{\"ok\":true}".getBytes(StandardCharsets.UTF_8), 0, Map.of());
        jdbc().update("DELETE FROM mcp_service_tag");
        jdbc().update("DELETE FROM mcp_service_auth_param");
        jdbc().update("DELETE FROM mcp_tool");
        jdbc().update("DELETE FROM mcp_service");
        jdbc().update("DELETE FROM mcp_tag");
        jdbc().update("DELETE FROM mcp_config");
        jdbc().update("DELETE FROM mcp_operation_log");
        jdbc().update("DELETE FROM mcp_negotiated_version");
        jdbc().update("DELETE FROM mcp_session");
        configService.invalidate(1L);
    }

    @Test
    void jsonCallValidatesInjectsFixedDynamicParamsAndAudits() throws Exception {
        Map<String, Object> service = new LinkedHashMap<>();
        service.put("name", "Echo Svc");
        service.put("shortName", "echo");
        service.put("urlPrefix", upstreamBase());
        service.put("enabled", true);
        List<Map<String, Object>> auth = new ArrayList<>();
        auth.add(authParam("HEADER", "X-Api-Key", "apiKey", "svc-secret", "fixed service key"));
        auth.add(authParam("QUERY", "tenant", "tenant", "", "empty fixed value"));
        auth.add(authParam("HEADER", "X-Dyn", "dynHeader", null, "dynamic service header"));
        auth.add(authParam("BODY_JSON", "injected", "injected", "from-service", "injected body field"));
        service.put("authParams", auth);
        String serviceId = createService(service);

        List<Map<String, Object>> headers = new ArrayList<>();
        headers.add(param("X-Trace", "trace", "string", null, true, "trace header"));
        headers.add(param("X-Fixed", "fixedH", "string", "fixed-tool", false, null));
        List<Map<String, Object>> query = new ArrayList<>();
        query.add(param("q", "q", "string", null, true, "search text"));
        query.get(0).put("nonEmpty", true);
        query.add(param("tags", "tags", "string[]", null, false, "tags"));
        List<Map<String, Object>> bodyParams = new ArrayList<>();
        bodyParams.add(param("message", "message", "string", null, true, "message"));
        bodyParams.add(param("count", "count", "number", null, false, "count"));
        bodyParams.add(param("meta", "meta", "object", null, false, "meta object"));
        bodyParams.add(param("region", "region", "string", "us", false, null));
        bodyParams.add(param("fixedNum", "fixedNum", "number", "7", false, null));
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("headers", headers);
        request.put("cookies", List.of());
        request.put("queryParams", query);
        request.put("requestBody", Map.of("type", "json", "params", bodyParams));
        Map<String, Object> response = Map.of("success", Map.of("type", "json"));
        createTool("echoJson", serviceId, "/items/{id}/echo", request, response);

        Map<String, Object> arguments = new LinkedHashMap<>();
        arguments.put("id", "a/b c");
        arguments.put("trace", "trace-val");
        arguments.put("q", "hello world");
        arguments.put("tags", List.of("t1", "t2"));
        arguments.put("message", "hi");
        arguments.put("count", 3);
        arguments.put("meta", Map.of("k", "v"));
        arguments.put("dynHeader", "dyn-val");
        arguments.put("apiKey", "evil");     // fixed service param: same-named argument ignored
        arguments.put("region", "override"); // fixed tool param: same-named argument ignored
        JsonNode result = callTool("echoJson", arguments, null);
        assertThat(result.get("isError").asBoolean()).isFalse();
        assertThat(result.get("content").get(0).get("type").asString()).isEqualTo("text");
        assertThat(result.get("content").get(0).get("text").asString()).contains("\"ok\":true");

        assertThat(REQUESTS).hasSize(1);
        Captured captured = REQUESTS.get(0);
        assertThat(captured.method()).isEqualTo("POST");
        assertThat(captured.rawPath()).isEqualTo("/api/items/a%2Fb%20c/echo");
        assertThat(captured.rawQuery()).isEqualTo("q=hello%20world&tags=t1&tags=t2&tenant=");
        assertThat(captured.header("X-Api-Key")).isEqualTo("svc-secret");
        assertThat(captured.header("X-Dyn")).isEqualTo("dyn-val");
        assertThat(captured.header("X-Trace")).isEqualTo("trace-val");
        assertThat(captured.header("X-Fixed")).isEqualTo("fixed-tool");
        assertThat(captured.header("Content-Type")).isEqualTo("application/json");
        JsonNode upstreamBody = JSON.readTree(captured.bodyText());
        assertThat(upstreamBody.get("message").asString()).isEqualTo("hi");
        assertThat(upstreamBody.get("count").isNumber()).isTrue();
        assertThat(upstreamBody.get("count").asInt()).isEqualTo(3);
        assertThat(upstreamBody.get("meta").get("k").asString()).isEqualTo("v");
        assertThat(upstreamBody.get("region").asString()).isEqualTo("us");
        assertThat(upstreamBody.get("fixedNum").asInt()).isEqualTo(7);
        assertThat(upstreamBody.get("injected").asString()).isEqualTo("from-service");

        auditBatchWriter.flushNow();
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_operation_log WHERE source = 'MCP' AND action = 'TOOLS_CALL'"
                        + " AND result = 'SUCCESS'", Integer.class)).isEqualTo(1);
        assertThat(jdbc().queryForObject(
                "SELECT target_name FROM mcp_operation_log WHERE action = 'TOOLS_CALL'", String.class))
                .isEqualTo("echoJson");
        assertThat(jdbc().queryForObject(
                "SELECT method FROM mcp_operation_log WHERE action = 'TOOLS_CALL'", String.class))
                .isEqualTo("tools/call");
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_operation_log WHERE action = 'TOOLS_CALL'"
                        + " AND detail_json IS NOT NULL AND service_id IS NOT NULL AND tool_id IS NOT NULL"
                        + " AND duration_ms IS NOT NULL AND request_id IS NOT NULL", Integer.class)).isEqualTo(1);
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_operation_log WHERE action = 'TOOLS_CALL' AND "
                        + detailText() + " LIKE '%isError%' AND " + detailText() + " LIKE '%httpStatus%'",
                Integer.class)).isEqualTo(1);
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_operation_log WHERE " + detailText() + " LIKE ?"
                        + " OR " + detailText() + " LIKE ? OR " + detailText() + " LIKE ?",
                Integer.class, "%svc-secret%", "%trace-val%", "%from-service%")).isZero();
    }

    @Test
    void argumentValidationAndOrGroupsReturnIsErrorWithoutUpstreamCall() throws Exception {
        String plain = createService(plainService("Plain Svc", "plain"));
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("headers", List.of(param("X-Trace", "trace", "string", null, true, "trace header")));
        request.put("cookies", List.of());
        Map<String, Object> qParam = param("q", "q", "string", null, false, "q");
        qParam.put("nonEmpty", true);
        request.put("queryParams", List.of(qParam));
        request.put("requestBody", Map.of("type", "json", "params", List.of(
                param("message", "message", "string", null, true, "message"),
                param("count", "count", "number", null, false, "count"))));
        createTool("validateTool", plain, "/validate", request, Map.of("success", Map.of("type", "json")));

        assertError(callTool("validateTool", Map.of("trace", "t", "message", "m", "unknown", "x"), null),
                "未知参数: unknown");
        assertError(callTool("validateTool", Map.of("trace", "t"), null), "缺少必填参数: message");
        assertError(callTool("validateTool", Map.of("trace", "t", "message", "m", "count", "three"), null),
                "参数类型错误: count");
        assertError(callTool("validateTool", Map.of("trace", "t", "message", "m", "q", ""), null),
                "参数不能为空: q");
        assertThat(REQUESTS).isEmpty();

        // OR service-auth group: none provided -> isError; one provided -> upstream call.
        Map<String, Object> orService = plainService("Or Svc", "orsvc");
        List<Map<String, Object>> orAuth = new ArrayList<>();
        orAuth.add(authParam("QUERY", "auth-b", "authB", null, "OR auth one"));
        orAuth.add(authParam("QUERY", "auth-c", "authC", null, "OR auth two"));
        orAuth.get(0).put("relation", "OR");
        orAuth.get(1).put("relation", "OR");
        orService.put("authParams", orAuth);
        String orServiceId = createService(orService);
        createTool("orTool", orServiceId, "/or", emptyRequest(), Map.of("success", Map.of("type", "json")));
        assertError(callTool("orTool", Map.of(), null), "OR 鉴权参数至少提供一个");
        assertThat(REQUESTS).isEmpty();
        JsonNode ok = callTool("orTool", Map.of("authB", "b-value"), null);
        assertThat(ok.get("isError").asBoolean()).isFalse();
        assertThat(REQUESTS).hasSize(1);
        assertThat(REQUESTS.get(0).rawQuery()).isEqualTo("auth-b=b-value");
    }

    @Test
    void upstreamFailureTimeoutRedirectAndBlobMapping() throws Exception {
        String serviceId = createService(plainService("Fail Svc", "fail"));
        createTool("failTool", serviceId, "/fail", emptyRequest(),
                Map.of("success", Map.of("type", "json"), "failure", Map.of("type", "json")));
        createTool("missingTool", serviceId, "/missing", emptyRequest(),
                Map.of("success", Map.of("type", "json")));
        createTool("redirectTool", serviceId, "/redirect", emptyRequest(),
                Map.of("success", Map.of("type", "json")));
        createTool("slowTool", serviceId, "/slow", emptyRequest(),
                Map.of("success", Map.of("type", "plainText")));
        createTool("imageTool", serviceId, "/image", emptyRequest(), blobResponse());
        createTool("audioTool", serviceId, "/audio", emptyRequest(), blobResponse());
        createTool("pdfTool", serviceId, "/pdf", emptyRequest(), blobResponse());
        createTool("bigTool", serviceId, "/big", emptyRequest(), blobResponse());
        createTool("textTool", serviceId, "/text", emptyRequest(), Map.of("success", Map.of("type", "plainText")));

        byte[] image = new byte[]{1, 2, 3};
        byte[] audio = new byte[]{4, 5, 6};
        byte[] pdf = new byte[]{7, 8, 9};
        byte[] big = new byte[1_100_000];
        for (int i = 0; i < big.length; i++) {
            big[i] = (byte) (i % 251);
        }
        responder = request -> switch (request.rawPath()) {
            case "/api/fail" -> new Response(500, "application/json",
                    "{\"error\":\"boom\"}".getBytes(StandardCharsets.UTF_8), 0, Map.of());
            case "/api/missing" -> new Response(404, "text/plain", new byte[0], 0, Map.of());
            case "/api/redirect" -> new Response(302, "text/plain", new byte[0], 0,
                    Map.of("Location", upstreamBase() + "/redirect-target"));
            case "/api/slow" -> new Response(200, "text/plain",
                    "late".getBytes(StandardCharsets.UTF_8), 1500, Map.of());
            case "/api/image" -> new Response(200, "image/png; charset=binary", image, 0, Map.of());
            case "/api/audio" -> new Response(200, "audio/mpeg", audio, 0, Map.of());
            case "/api/pdf" -> new Response(200, "application/pdf", pdf, 0, Map.of());
            case "/api/big" -> new Response(200, "application/octet-stream", big, 0, Map.of());
            case "/api/text" -> new Response(200, "text/plain",
                    "hello plain".getBytes(StandardCharsets.UTF_8), 0, Map.of());
            default -> new Response(200, "application/json",
                    "{\"ok\":true}".getBytes(StandardCharsets.UTF_8), 0, Map.of());
        };

        JsonNode failed = callTool("failTool", Map.of(), null);
        assertThat(failed.get("isError").asBoolean()).isTrue();
        assertThat(failed.get("content").get(0).get("text").asString()).contains("boom");

        JsonNode missing = callTool("missingTool", Map.of(), null);
        assertThat(missing.get("isError").asBoolean()).isTrue();
        assertThat(missing.get("content").get(0).get("text").asString()).contains("HTTP 404");

        JsonNode redirected = callTool("redirectTool", Map.of(), null);
        assertThat(redirected.get("isError").asBoolean()).isTrue();
        assertThat(redirected.get("content").get(0).get("text").asString()).contains("302");
        assertThat(REQUESTS).noneMatch(request -> request.rawPath().equals("/api/redirect-target"));

        JsonNode text = callTool("textTool", Map.of(), null);
        assertThat(text.get("isError").asBoolean()).isFalse();
        assertThat(text.get("content").get(0).get("text").asString()).isEqualTo("hello plain");

        // Blob base64 mode: image -> image, audio -> audio (effective 2025-03-26), other -> embedded resource.
        JsonNode imageResult = callTool("imageTool", Map.of(), null);
        JsonNode imageBlock = imageResult.get("content").get(0);
        assertThat(imageBlock.get("type").asString()).isEqualTo("image");
        assertThat(imageBlock.get("data").asString()).isEqualTo(Base64.getEncoder().encodeToString(image));
        assertThat(imageBlock.get("mimeType").asString()).isEqualTo("image/png");

        JsonNode audioResult = callTool("audioTool", Map.of(), "2025-03-26");
        assertThat(audioResult.get("content").get(0).get("type").asString()).isEqualTo("audio");
        assertThat(audioResult.get("content").get(0).get("data").asString())
                .isEqualTo(Base64.getEncoder().encodeToString(audio));

        JsonNode pdfResult = callTool("pdfTool", Map.of(), null);
        JsonNode pdfBlock = pdfResult.get("content").get(0);
        assertThat(pdfBlock.get("type").asString()).isEqualTo("resource");
        assertThat(pdfBlock.get("resource").get("mimeType").asString()).isEqualTo("application/pdf");
        assertThat(pdfBlock.get("resource").get("uri").asString())
                .startsWith("artifact://inline/").hasSize("artifact://inline/".length() + 64);
        assertThat(pdfBlock.get("resource").get("blob").asString())
                .isEqualTo(Base64.getEncoder().encodeToString(pdf));

        // Warning threshold is configurable and does not truncate the payload.
        jdbc().update("INSERT INTO mcp_config (id, scope, tenant_id, config_key, value, value_type,"
                + " created_at, updated_at, version) VALUES (?, 'TENANT', 1, ?, ?, 'INT',"
                + " CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 0)",
                990301L, "artifact.size_warn_mb", "1");
        configService.invalidate(1L);
        JsonNode bigResult = callTool("bigTool", Map.of(), null);
        assertThat(bigResult.get("isError").asBoolean()).isFalse();
        assertThat(bigResult.get("content").size()).isEqualTo(2);
        assertThat(bigResult.get("content").get(0).get("type").asString()).isEqualTo("text");
        assertThat(bigResult.get("content").get(0).get("text").asString()).contains("超过告警阈值");
        assertThat(bigResult.get("content").get(1).get("type").asString()).isEqualTo("resource");
        assertThat(Base64.getDecoder().decode(
                bigResult.get("content").get(1).get("resource").get("blob").asString())).hasSize(big.length);

        // Timeout override (500ms) turns a 1500ms upstream into isError.
        jdbc().update("INSERT INTO mcp_config (id, scope, tenant_id, config_key, value, value_type,"
                + " created_at, updated_at, version) VALUES (?, 'TENANT', 1, ?, ?, 'INT',"
                + " CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 0)",
                990302L, "mcp.upstream_timeout_ms", "500");
        configService.invalidate(1L);
        long started = System.nanoTime();
        JsonNode timedOut = callTool("slowTool", Map.of(), null);
        long elapsedMs = (System.nanoTime() - started) / 1_000_000L;
        assertThat(timedOut.get("isError").asBoolean()).isTrue();
        assertThat(timedOut.get("content").get(0).get("text").asString()).contains("超时");
        assertThat(elapsedMs).isLessThan(5000L);

        // Audit rows: SUCCESS/FAIL, httpStatus/isError only, no credentials or arguments.
        auditBatchWriter.flushNow();
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_operation_log WHERE source = 'MCP' AND action = 'TOOLS_CALL'",
                Integer.class)).isEqualTo(9);
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_operation_log WHERE action = 'TOOLS_CALL' AND result = 'FAIL'",
                Integer.class)).isGreaterThanOrEqualTo(4);
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_operation_log WHERE action = 'TOOLS_CALL' AND result = 'FAIL'"
                        + " AND " + detailText() + " LIKE '%isError%'", Integer.class))
                .isGreaterThanOrEqualTo(4);
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_operation_log WHERE action = 'TOOLS_CALL' AND result = 'FAIL'"
                        + " AND " + detailText() + " LIKE '%httpStatus%'", Integer.class))
                .isGreaterThanOrEqualTo(3);
    }

    @Test
    void cookieMergeOctetStreamAndIncompatibleAuthLocations() throws Exception {
        // Cookie: tool cookies + service COOKIE auth merge into one header; the
        // service-level value overrides a same-named tool cookie.
        Map<String, Object> cookieService = plainService("Cookie Auth Svc", "ckauth");
        List<Map<String, Object>> cookieAuth = new ArrayList<>();
        cookieAuth.add(authParam("COOKIE", "svc_cookie", "svc_cookie", "svc-val", "service cookie"));
        cookieAuth.add(authParam("COOKIE", "same", "same", "svc-override", "overrides tool cookie"));
        cookieService.put("authParams", cookieAuth);
        String cookieSvc = createService(cookieService);
        Map<String, Object> cookieRequest = new LinkedHashMap<>();
        cookieRequest.put("headers", List.of());
        List<Map<String, Object>> toolCookies = new ArrayList<>();
        toolCookies.add(param("fixed", "fixed", "string", "tool-fixed", false, null));
        toolCookies.add(param("same", "same", "string", "tool-val", false, null));
        toolCookies.add(param("dynC", "dynC", "string", null, false, "dynamic cookie"));
        cookieRequest.put("cookies", toolCookies);
        cookieRequest.put("queryParams", List.of());
        cookieRequest.put("requestBody", Map.of("type", "none", "params", List.of()));
        createTool("cookieTool", cookieSvc, "/cookies", cookieRequest,
                Map.of("success", Map.of("type", "json")));

        JsonNode cookies = callTool("cookieTool", Map.of("dynC", "dyn-val"), null);
        assertThat(cookies.get("isError").asBoolean()).isFalse();
        assertThat(REQUESTS).hasSize(1);
        Captured cookieCaptured = REQUESTS.get(0);
        assertThat(cookieCaptured.header("Cookie"))
                .isEqualTo("fixed=tool-fixed; same=svc-override; dynC=dyn-val; svc_cookie=svc-val");
        assertThat(cookieCaptured.headers().entrySet().stream()
                .filter(entry -> entry.getKey().equalsIgnoreCase("Cookie")).count()).isEqualTo(1);

        // BLOB_BASE64 + submitAs=octet-stream: raw bytes and blobConfig content type,
        // no multipart envelope.
        String octetSvc = createService(plainService("Octet Svc", "octet"));
        Map<String, Object> blob = param("file", "file", "BLOB_BASE64", null, true, "blob");
        blob.put("blobConfig", Map.of("submitAs", "octet-stream", "fieldName", "file",
                "fileName", "x.bin", "contentType", "application/x-octet"));
        Map<String, Object> formRequest = new LinkedHashMap<>();
        formRequest.put("headers", List.of());
        formRequest.put("cookies", List.of());
        formRequest.put("queryParams", List.of());
        formRequest.put("requestBody", Map.of("type", "formData", "params", List.of(blob)));
        createTool("octetTool", octetSvc, "/octet", formRequest,
                Map.of("success", Map.of("type", "json")));
        byte[] rawPayload = "octet-payload".getBytes(StandardCharsets.UTF_8);
        JsonNode octet = callTool("octetTool",
                Map.of("file", Base64.getEncoder().encodeToString(rawPayload)), null);
        assertThat(octet.get("isError").asBoolean()).isFalse();
        assertThat(REQUESTS).hasSize(2);
        Captured octetCaptured = REQUESTS.get(1);
        assertThat(octetCaptured.header("Content-Type")).isEqualTo("application/x-octet");
        assertThat(octetCaptured.body()).isEqualTo(rawPayload);
        assertThat(octetCaptured.bodyText()).doesNotContain("multipart");

        // BODY_RAW at a location that accepts it (none body): raw UTF-8 text body.
        String rawInjectSvc = createService(serviceWithSingleAuth(
                "Raw Inject Svc", "rawinj", "BODY_RAW", "rawBody", "raw-injected"));
        createTool("rawInjectTool", rawInjectSvc, "/raw-inject", emptyRequest(),
                Map.of("success", Map.of("type", "json")));
        JsonNode rawInjected = callTool("rawInjectTool", Map.of(), null);
        assertThat(rawInjected.get("isError").asBoolean()).isFalse();
        assertThat(REQUESTS).hasSize(3);
        Captured rawCaptured = REQUESTS.get(2);
        assertThat(rawCaptured.header("Content-Type")).contains("text/plain");
        assertThat(rawCaptured.bodyText()).isEqualTo("raw-injected");

        // FORM_DATA auth becomes a text part of the multipart body.
        String formInjectSvc = createService(serviceWithSingleAuth(
                "Form Inject Svc", "fminj", "FORM_DATA", "formField", "form-injected"));
        createTool("formInjectTool", formInjectSvc, "/form-inject", formTextRequest(),
                Map.of("success", Map.of("type", "json")));
        JsonNode formInjected = callTool("formInjectTool", Map.of("text", "tool-part"), null);
        assertThat(formInjected.get("isError").asBoolean()).isFalse();
        assertThat(REQUESTS).hasSize(4);
        Captured formCaptured = REQUESTS.get(3);
        assertThat(formCaptured.header("Content-Type")).startsWith("multipart/form-data; boundary=");
        assertThat(formCaptured.bodyText()).contains("name=\"text\"", "tool-part",
                "name=\"formField\"", "form-injected");

        // Auth location inconsistent with the request-body type -> isError, no upstream call.
        int before = REQUESTS.size();

        String formAuthSvc = createService(serviceWithSingleAuth(
                "Form Auth Svc", "formauth", "FORM_DATA", "field", "form-val"));
        createTool("formAuthJsonTool", formAuthSvc, "/bad-json", jsonRequest(),
                Map.of("success", Map.of("type", "json")));
        assertError(callTool("formAuthJsonTool", Map.of("message", "x"), null), "不兼容");

        createTool("formAuthNoneTool", formAuthSvc, "/bad-none", emptyRequest(),
                Map.of("success", Map.of("type", "json")));
        assertError(callTool("formAuthNoneTool", Map.of(), null), "不兼容");

        String jsonAuthSvc = createService(serviceWithSingleAuth(
                "Json Auth Svc", "jsonauth", "BODY_JSON", "injected", "svc-value"));
        createTool("jsonAuthFormTool", jsonAuthSvc, "/bad-form-json", formTextRequest(),
                Map.of("success", Map.of("type", "json")));
        assertError(callTool("jsonAuthFormTool", Map.of("text", "t"), null), "不兼容");

        String rawAuthSvc = createService(serviceWithSingleAuth(
                "Raw Auth Svc", "rawauth", "BODY_RAW", "rawBody", "raw-value"));
        createTool("rawAuthFormTool", rawAuthSvc, "/bad-form-raw", formTextRequest(),
                Map.of("success", Map.of("type", "json")));
        assertError(callTool("rawAuthFormTool", Map.of("text", "t"), null), "不兼容");

        assertThat(REQUESTS).hasSize(before);
    }

    @Test
    void responseLargerThan64mbIsAnErrorWithoutTruncation() throws Exception {
        String serviceId = createService(plainService("Huge Svc", "huge"));
        createTool("hugeTool", serviceId, "/too-big", emptyRequest(),
                Map.of("success", Map.of("type", "json")));
        byte[] huge = new byte[64 * 1024 * 1024 + 1];
        java.util.Arrays.fill(huge, (byte) 'a');
        responder = request -> new Response(200, "application/json", huge, 0, Map.of());

        JsonNode result = callTool("hugeTool", Map.of(), null);
        assertThat(result.get("isError").asBoolean()).isTrue();
        assertThat(result.get("content").get(0).get("text").asString()).contains("64MB");
        assertThat(REQUESTS).hasSize(1);
    }

    // ---- helpers -----------------------------------------------------------

    private static String upstreamBase() {
        return "http://127.0.0.1:" + upstreamPort + "/api";
    }

    private static Map<String, Object> plainService(String name, String shortName) {
        Map<String, Object> service = new LinkedHashMap<>();
        service.put("name", name);
        service.put("shortName", shortName);
        service.put("urlPrefix", "http://127.0.0.1:" + upstreamPort + "/api");
        service.put("enabled", true);
        return service;
    }

    private static Map<String, Object> emptyRequest() {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("headers", List.of());
        request.put("cookies", List.of());
        request.put("queryParams", List.of());
        request.put("requestBody", Map.of("type", "none", "params", List.of()));
        return request;
    }

    private static Map<String, Object> jsonRequest() {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("headers", List.of());
        request.put("cookies", List.of());
        request.put("queryParams", List.of());
        request.put("requestBody", Map.of("type", "json", "params", List.of(
                param("message", "message", "string", null, true, "message"))));
        return request;
    }

    private static Map<String, Object> formTextRequest() {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("headers", List.of());
        request.put("cookies", List.of());
        request.put("queryParams", List.of());
        request.put("requestBody", Map.of("type", "formData", "params", List.of(
                param("text", "text", "string", null, true, "text part"))));
        return request;
    }

    private static Map<String, Object> serviceWithSingleAuth(
            String name, String shortName, String location, String originName, String value) {
        Map<String, Object> service = plainService(name, shortName);
        List<Map<String, Object>> auth = new ArrayList<>();
        auth.add(authParam(location, originName, originName, value, "service auth"));
        service.put("authParams", auth);
        return service;
    }

    private static Map<String, Object> blobResponse() {
        return Map.of("success", Map.of("type", "blob", "mode", "base64"));
    }

    private JsonNode callTool(String name, Map<String, Object> arguments, String versionHeader)
            throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("jsonrpc", "2.0");
        body.put("id", 1);
        body.put("method", "tools/call");
        body.put("params", Map.of("name", name, "arguments", arguments));
        var builder = post("/mcp").contentType(MediaType.APPLICATION_JSON)
                .header("Accept", ACCEPT_BOTH)
                .content(JSON.writeValueAsString(body));
        if (versionHeader != null) {
            builder.header("MCP-Protocol-Version", versionHeader);
        }
        MvcResult result = mockMvc.perform(builder).andReturn();
        assertThat(result.getResponse().getStatus())
                .as(result.getResponse().getContentAsString()).isEqualTo(200);
        JsonNode root = body(result);
        assertThat(root.has("result")).as(root.toString()).isTrue();
        return root.get("result");
    }

    private static void assertError(JsonNode result, String expectedMessagePart) {
        assertThat(result.get("isError").asBoolean()).isTrue();
        assertThat(result.get("content").get(0).get("type").asString()).isEqualTo("text");
        assertThat(result.get("content").get(0).get("text").asString()).contains(expectedMessagePart);
    }

    private String createService(Map<String, Object> body) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/services")
                        .contentType(MediaType.APPLICATION_JSON).content(JSON.writeValueAsString(body)))
                .andReturn();
        assertThat(result.getResponse().getStatus())
                .as(result.getResponse().getContentAsString()).isEqualTo(200);
        return body(result).get("data").get("id").asString();
    }

    private void createTool(
            String name, String serviceId, String originPath,
            Map<String, Object> request, Map<String, Object> response) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("httpMethod", "POST");
        body.put("serviceId", serviceId);
        body.put("originPath", originPath);
        body.put("request", request);
        body.put("response", response);
        MvcResult result = mockMvc.perform(post("/api/v1/tools")
                        .contentType(MediaType.APPLICATION_JSON).content(JSON.writeValueAsString(body)))
                .andReturn();
        assertThat(result.getResponse().getStatus())
                .as(result.getResponse().getContentAsString()).isEqualTo(200);
    }

    private static Map<String, Object> authParam(
            String location, String originName, String mcpName, String value, String description) {
        LinkedHashMap<String, Object> param = new LinkedHashMap<>();
        param.put("location", location);
        param.put("originName", originName);
        param.put("mcpName", mcpName);
        param.put("value", value);
        param.put("sensitive", true);
        param.put("relation", "AND");
        if (description != null) {
            param.put("description", description);
        }
        return param;
    }

    private static Map<String, Object> param(
            String originName, String mcpName, String type, String value,
            boolean required, String description) {
        LinkedHashMap<String, Object> param = new LinkedHashMap<>();
        param.put("originName", originName);
        param.put("mcpName", mcpName);
        param.put("type", type);
        param.put("value", value);
        param.put("required", required);
        param.put("sensitive", false);
        if (description != null) {
            param.put("description", description);
        }
        return param;
    }

    private static String detailText() {
        return "postgresql".equals(TEST_DIALECT) ? "CAST(detail_json AS TEXT)" : "CAST(detail_json AS CHAR)";
    }

    private static JsonNode body(MvcResult result) {
        try {
            return JSON.readTree(result.getResponse().getContentAsString());
        } catch (Exception ex) {
            throw new AssertionError("not JSON: " + ex.getMessage(), ex);
        }
    }
}
