package com.veronicadavichi.mcprestbridge.it;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.veronicadavichi.mcprestbridge.artifacts.service.ArtifactCleanupScheduler;
import com.veronicadavichi.mcprestbridge.artifacts.storage.ArtifactStorage;
import com.veronicadavichi.mcprestbridge.artifacts.service.ArtifactUrlSigner;
import com.veronicadavichi.mcprestbridge.artifacts.storage.LocalArtifactStorage;
import com.veronicadavichi.mcprestbridge.auth.TokenCodec;
import com.veronicadavichi.mcprestbridge.config.JacksonConfig;
import com.veronicadavichi.mcprestbridge.config.StartupGuard;
import com.veronicadavichi.mcprestbridge.infra.service.AuditBatchWriter;
import com.veronicadavichi.mcprestbridge.infra.service.CleanupBatchExecutor;
import com.veronicadavichi.mcprestbridge.infra.service.CleanupService;
import com.veronicadavichi.mcprestbridge.modules.config.service.ConfigService;
import com.veronicadavichi.mcprestbridge.support.AbstractIntegrationTest;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.restassured.response.Response;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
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
 * 008 end-to-end: uri blob artifacts + signed downloads (Range, tamper, expiry,
 * cross-tenant, async counter), version/config matrix, BLOB inputs + BLOB_FETCH
 * audit, cleanup dispatch and config bounds. SSRF 8 acceptance cases and
 * fetch-level success/redirect/size/timeout/rebind are covered by
 * {@code com.veronicadavichi.mcprestbridge.artifacts.security.SsrfGuardTest} and
 * {@code com.veronicadavichi.mcprestbridge.artifacts.security.UrlBlobFetcherTest}.
 */
class ArtifactIntegrationTest extends AbstractIntegrationTest {

    private static final JsonMapper JSON = JacksonConfig.mapperForTests();
    private static final String ACCEPT_BOTH = "application/json, text/event-stream";

    private static HttpServer upstream;
    private static int upstreamPort;
    private static final List<Captured> REQUESTS = new CopyOnWriteArrayList<>();
    private static volatile Responder responder = request -> new UpstreamResponse(
            200, "application/json", "{\"ok\":true}".getBytes(StandardCharsets.UTF_8), 0, Map.of());

    @Autowired
    private AuditBatchWriter auditBatchWriter;
    @Autowired
    private ConfigService configService;
    @Autowired
    private Clock clock;
    @Autowired
    private ArtifactUrlSigner signer;
    @Autowired
    private CleanupService cleanupService;
    @Autowired
    private LocalArtifactStorage localStorage;
    @Autowired
    private StartupGuard startupGuard;
    @Autowired
    private ArtifactCleanupScheduler cleanupScheduler;

    record Captured(String method, String rawPath, String rawQuery,
                    Map<String, List<String>> headers, byte[] body) {
        String bodyText() {
            return new String(body, StandardCharsets.ISO_8859_1);
        }
    }

    record UpstreamResponse(int status, String contentType, byte[] body, long delayMs, Map<String, String> headers) {
    }

    @FunctionalInterface
    interface Responder {
        UpstreamResponse respond(Captured request);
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
            UpstreamResponse response = responder.respond(captured);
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

    private static void writeResponse(HttpExchange exchange, UpstreamResponse response) throws IOException {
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
    void clean() throws Exception {
        auditBatchWriter.flushNow();
        REQUESTS.clear();
        responder = request -> new UpstreamResponse(
                200, "application/json", "{\"ok\":true}".getBytes(StandardCharsets.UTF_8), 0, Map.of());
        jdbc().update("DELETE FROM mcp_artifact");
        jdbc().update("DELETE FROM mcp_operation_log");
        jdbc().update("DELETE FROM mcp_service_tag");
        jdbc().update("DELETE FROM mcp_service_auth_param");
        jdbc().update("DELETE FROM mcp_tool");
        jdbc().update("DELETE FROM mcp_service");
        jdbc().update("DELETE FROM mcp_tag");
        jdbc().update("DELETE FROM mcp_config");
        jdbc().update("DELETE FROM mcp_negotiated_version");
        jdbc().update("DELETE FROM mcp_session");
        configService.invalidate(1L);
        deleteRecursively(startupGuard.properties().storageLocalRoot().resolve("artifacts"));
    }

    // ---- 1. uri artifact + signed download + Range + tamper -----------------

    @Test
    void uriBlobStoresArtifactSignsUrlAndServesRangeDownloads() throws Exception {
        byte[] pdf = new byte[1000];
        for (int i = 0; i < pdf.length; i++) {
            pdf[i] = (byte) (i % 251);
        }
        responder = request -> new UpstreamResponse(200, "application/pdf; charset=binary", pdf, 0,
                Map.of("Content-Disposition", "attachment; filename=\"report.pdf\""));
        String serviceId = createService(plainService("Artifact Svc", "artifact"));
        createTool("uriTool", serviceId, "/download", emptyRequest(),
                Map.of("success", Map.of("type", "blob", "mode", "uri")));

        JsonNode result = callTool("uriTool", Map.of(), "2025-06-18");
        assertThat(result.get("isError").asBoolean()).isFalse();
        JsonNode link = result.get("content").get(0);
        assertThat(link.get("type").asString()).isEqualTo("resource_link");
        assertThat(link.get("name").asString()).isEqualTo("report.pdf");
        assertThat(link.get("mimeType").asString()).isEqualTo("application/pdf");
        assertThat(link.get("size").asInt()).isEqualTo(pdf.length);
        assertThat(link.has("blob")).isFalse();
        String url = link.get("uri").asString();
        assertThat(url).startsWith("http://localhost:" + port + "/artifacts/");
        URI signed = URI.create(url);
        long artifactId = Long.parseLong(signed.getPath().substring(signed.getPath().lastIndexOf('/') + 1));
        String exp = queryParam(signed, "exp");
        String sig = queryParam(signed, "sig");
        assertThat(exp).matches("[0-9]+");
        assertThat(sig).matches("[0-9a-f]{64}");

        // Row + file are consistent and stored safely.
        assertThat(jdbc().queryForObject(
                "SELECT storage_type FROM mcp_artifact WHERE id = ?", String.class, artifactId))
                .isEqualTo("LOCAL");
        String storageKey = jdbc().queryForObject(
                "SELECT storage_key FROM mcp_artifact WHERE id = ?", String.class, artifactId);
        assertThat(storageKey).startsWith("artifacts/1/").endsWith("/" + artifactId);
        assertThat(storageKey).doesNotContain("..");
        assertThat(jdbc().queryForObject(
                "SELECT file_name FROM mcp_artifact WHERE id = ?", String.class, artifactId))
                .isEqualTo("report.pdf");
        assertThat(jdbc().queryForObject(
                "SELECT content_type FROM mcp_artifact WHERE id = ?", String.class, artifactId))
                .isEqualTo("application/pdf");
        assertThat(jdbc().queryForObject(
                "SELECT size_bytes FROM mcp_artifact WHERE id = ?", Long.class, artifactId))
                .isEqualTo((long) pdf.length);
        assertThat(jdbc().queryForObject(
                "SELECT sha256 FROM mcp_artifact WHERE id = ?", String.class, artifactId))
                .isEqualTo(TokenCodec.sha256Hex(pdf));
        assertThat(jdbc().queryForObject(
                "SELECT service_id FROM mcp_artifact WHERE id = ?", Long.class, artifactId))
                .isEqualTo(Long.parseLong(serviceId));
        assertThat(jdbc().queryForObject(
                "SELECT tool_id FROM mcp_artifact WHERE id = ?", Long.class, artifactId)).isNotNull();
        Instant expiresAt = jdbc().queryForObject(
                "SELECT expires_at FROM mcp_artifact WHERE id = ?", Timestamp.class, artifactId).toInstant();
        assertThat(expiresAt).isBetween(clock.instant().plus(Duration.ofHours(167)),
                clock.instant().plus(Duration.ofHours(169)));
        Path file = startupGuard.properties().storageLocalRoot().resolve(storageKey);
        assertThat(file).isRegularFile();
        assertThat(Files.readAllBytes(file)).isEqualTo(pdf);

        // Full download: no cookie/header auth, raw bytes, content headers.
        Response full = given().redirects().follow(false).when().get(url);
        assertThat(full.statusCode()).isEqualTo(200);
        assertThat(full.asByteArray()).isEqualTo(pdf);
        assertThat(full.header("Content-Type")).isEqualTo("application/pdf");
        assertThat(full.header("Accept-Ranges")).isEqualTo("bytes");
        assertThat(full.header("Content-Length")).isEqualTo(String.valueOf(pdf.length));
        assertThat(full.header("Content-Disposition"))
                .contains("attachment", "filename=\"report.pdf\"", "filename*=UTF-8''report.pdf");

        // Single Range forms.
        Response prefix = given().header("Range", "bytes=0-9").when().get(url);
        assertThat(prefix.statusCode()).isEqualTo(206);
        assertThat(prefix.header("Content-Range")).isEqualTo("bytes 0-9/1000");
        assertThat(prefix.header("Content-Length")).isEqualTo("10");
        assertThat(prefix.asByteArray()).isEqualTo(java.util.Arrays.copyOfRange(pdf, 0, 10));
        Response suffix = given().header("Range", "bytes=-10").when().get(url);
        assertThat(suffix.statusCode()).isEqualTo(206);
        assertThat(suffix.header("Content-Range")).isEqualTo("bytes 990-999/1000");
        assertThat(suffix.asByteArray()).isEqualTo(java.util.Arrays.copyOfRange(pdf, 990, 1000));
        Response open = given().header("Range", "bytes=990-").when().get(url);
        assertThat(open.statusCode()).isEqualTo(206);
        assertThat(open.header("Content-Range")).isEqualTo("bytes 990-999/1000");
        Response invalid = given().header("Range", "bytes=5000-6000").when().get(url);
        assertThat(invalid.statusCode()).isEqualTo(416);
        assertThat(invalid.header("Content-Range")).isEqualTo("bytes */1000");
        assertThat(invalid.asString()).isEmpty();
        Response multi = given().header("Range", "bytes=0-1,5-6").when().get(url);
        assertThat(multi.statusCode()).isEqualTo(416);

        // Tampered sig/exp/id, unknown id and a cross-tenant signature are all empty 404.
        String badSig = url.replace(sig, sig.substring(0, 63) + (sig.endsWith("0") ? "1" : "0"));
        assertEmpty404(given().when().get(badSig));
        assertEmpty404(given().when().get("http://localhost:" + port + "/artifacts/" + artifactId));
        assertEmpty404(given().when().get("http://localhost:" + port + "/artifacts/" + artifactId
                + "?exp=abc&sig=" + sig));
        assertEmpty404(given().when().get("http://localhost:" + port + "/artifacts/" + artifactId
                + "?exp=" + exp + "&sig=not-a-signature"));
        assertEmpty404(given().when().get(url.replace("exp=" + exp, "exp=" + (Long.parseLong(exp) + 1))));
        assertEmpty404(given().when().get(url.replace("/artifacts/" + artifactId, "/artifacts/" + (artifactId + 1))));
        long expSeconds = Long.parseLong(exp);
        String crossTenant = "http://localhost:" + port + "/artifacts/" + artifactId
                + "?exp=" + expSeconds + "&sig=" + signer.sign(artifactId, 2L, expSeconds);
        assertEmpty404(given().when().get(crossTenant));
        long now = clock.instant().getEpochSecond();
        assertEmpty404(given().when().get("http://localhost:" + port + "/artifacts/" + artifactId
                + "?exp=" + (now - 31) + "&sig=" + signer.sign(artifactId, 1L, now - 31)));
        Response withinTolerance = given().when().get("http://localhost:" + port + "/artifacts/" + artifactId
                + "?exp=" + (now - 10) + "&sig=" + signer.sign(artifactId, 1L, now - 10));
        assertThat(withinTolerance.statusCode()).isEqualTo(200);

        // Successful downloads (200/206/within tolerance) update asynchronously; 404/416 never count.
        awaitDownloadCount(artifactId, 5);
        assertThat(jdbc().queryForObject(
                "SELECT last_download_at FROM mcp_artifact WHERE id = ?", Timestamp.class, artifactId))
                .isNotNull();
        assertEmpty404(given().when().get(badSig));
        assertThat(given().header("Range", "bytes=5000-6000").when().get(url).statusCode()).isEqualTo(416);
        Thread.sleep(300L);
        assertThat(jdbc().queryForObject(
                "SELECT download_count FROM mcp_artifact WHERE id = ?", Integer.class, artifactId))
                .isEqualTo(5);

        // Expired artifact metadata rejects even a valid, unexpired URL signature.
        jdbc().update("UPDATE mcp_artifact SET expires_at = ? WHERE id = ?",
                Timestamp.from(clock.instant().minusSeconds(60)), artifactId);
        assertEmpty404(given().when().get(url));
    }

    @Test
    void uriWriteFailureBecomesIsError() throws Exception {
        byte[] pdf = new byte[]{1, 2, 3};
        responder = request -> new UpstreamResponse(200, "application/pdf", pdf, 0, Map.of());
        String serviceId = createService(plainService("Broken Storage Svc", "brkstore"));
        createTool("brokenTool", serviceId, "/download", emptyRequest(),
                Map.of("success", Map.of("type", "blob", "mode", "uri")));
        Path blocker = startupGuard.properties().storageLocalRoot().resolve("artifacts");
        deleteRecursively(blocker);
        Files.writeString(blocker, "not a directory");
        try {
            JsonNode result = callTool("brokenTool", Map.of(), "2025-06-18");
            assertThat(result.get("isError").asBoolean()).isTrue();
            assertThat(result.get("content").get(0).get("text").asString()).contains("产物存储失败");
            assertThat(jdbc().queryForObject("SELECT COUNT(*) FROM mcp_artifact", Integer.class)).isZero();
        } finally {
            Files.deleteIfExists(blocker);
        }
    }

    // ---- 2. version matrix, file interface toggle, tenant config ------------

    @Test
    void uriVersionMatrixAndFileInterfaceAndArtifactConfig() throws Exception {
        byte[] pdf = new byte[]{37, 80, 68, 70};
        responder = request -> new UpstreamResponse(200, "application/pdf", pdf, 0, Map.of());
        String serviceId = createService(plainService("Matrix Svc", "matrix"));
        createTool("matrixTool", serviceId, "/download", emptyRequest(),
                Map.of("success", Map.of("type", "blob", "mode", "uri")));

        // 2025-03-26 -> text URL; 2025-06-18 and 2025-11-25 -> resource_link.
        for (String version : List.of("2025-03-26", "2025-06-18", "2025-11-25")) {
            JsonNode result = callTool("matrixTool", Map.of(), version);
            JsonNode block = result.get("content").get(0);
            if ("2025-03-26".equals(version)) {
                assertThat(block.get("type").asString()).isEqualTo("text");
                assertThat(block.get("text").asString()).startsWith("http://localhost:" + port + "/artifacts/");
            } else {
                assertThat(block.get("type").asString()).isEqualTo("resource_link");
                assertThat(block.get("name").asString()).startsWith("matrixTool_");
            }
        }

        // File interface disabled lowers the effective version to 2025-03-26 -> text URL.
        insertConfig(990311L, "TENANT", 1L, "mcp.file_interface_enabled", "false", "BOOL");
        configService.invalidate(1L);
        JsonNode downgraded = callTool("matrixTool", Map.of(), "2025-11-25");
        assertThat(downgraded.get("content").get(0).get("type").asString()).isEqualTo("text");
        jdbc().update("UPDATE mcp_config SET value = 'true' WHERE id = 990311");
        configService.invalidate(1L);
        assertThat(callTool("matrixTool", Map.of(), "2025-11-25")
                .get("content").get(0).get("type").asString()).isEqualTo("resource_link");

        // Tenant overrides change artifact TTL and signed URL TTL (bounded reader).
        insertConfig(990312L, "TENANT", 1L, "artifact.ttl_hours", "2", "INT");
        insertConfig(990313L, "TENANT", 1L, "artifact.url_ttl_minutes", "5", "INT");
        configService.invalidate(1L);
        long before = clock.instant().getEpochSecond();
        JsonNode configured = callTool("matrixTool", Map.of(), "2025-06-18");
        String url = configured.get("content").get(0).get("uri").asString();
        URI signed = URI.create(url);
        long artifactId = Long.parseLong(signed.getPath().substring(signed.getPath().lastIndexOf('/') + 1));
        long exp = Long.parseLong(queryParam(signed, "exp"));
        assertThat(exp).isBetween(before + 295, before + 310);
        Instant expiresAt = jdbc().queryForObject(
                "SELECT expires_at FROM mcp_artifact WHERE id = ?", Timestamp.class, artifactId).toInstant();
        assertThat(expiresAt).isBetween(clock.instant().plus(Duration.ofMinutes(119)),
                clock.instant().plus(Duration.ofMinutes(121)));

        // Bounds fall back to defaults; all reads come from ConfigService.
        jdbc().update("UPDATE mcp_config SET value = '0' WHERE id = 990312");
        jdbc().update("UPDATE mcp_config SET value = '1441' WHERE id = 990313");
        configService.invalidate(1L);
        assertThat(configService.artifactTtlHours(1L)).isEqualTo(168);
        assertThat(configService.artifactUrlTtlMinutes(1L)).isEqualTo(15);
        jdbc().update("UPDATE mcp_config SET value = '2' WHERE id = 990312");
        jdbc().update("UPDATE mcp_config SET value = '5' WHERE id = 990313");
        configService.invalidate(1L);
        assertThat(configService.artifactTtlHours(1L)).isEqualTo(2);
        assertThat(configService.artifactUrlTtlMinutes(1L)).isEqualTo(5);
        insertConfig(990315L, "TENANT", 1L, "artifact.size_warn_mb", "0", "INT");
        configService.invalidate(1L);
        assertThat(configService.artifactSizeWarnMb(1L)).isEqualTo(20);

        assertThat(configService.artifactCleanupCron()).isEqualTo("0 30 3 * * ?");
        insertConfig(990314L, "GLOBAL", 0L, "artifact.cleanup_cron", "0 15 4 * * ?", "STRING");
        assertThat(configService.artifactCleanupCron()).isEqualTo("0 15 4 * * ?");
        jdbc().update("UPDATE mcp_config SET value = 'not-a-cron' WHERE id = 990314");
        assertThat(configService.artifactCleanupCron()).isEqualTo("0 30 3 * * ?");
        assertThat(cleanupScheduler.cronExpression()).contains("30 3");
    }

    // ---- 3. BLOB inputs + BLOB_FETCH audit ----------------------------------

    @Test
    void blobBase64IsStrictAndUnsafeBlobUrlsWriteFailAudit() throws Exception {
        String serviceId = createService(plainService("Blob Svc", "blob"));
        Map<String, Object> base64Param = param("file", "file", "BLOB_BASE64", null, true, "base64 file");
        base64Param.put("blobConfig", Map.of(
                "submitAs", "multipart", "fieldName", "file",
                "fileName", "a.txt", "contentType", "text/plain"));
        Map<String, Object> base64Request = new LinkedHashMap<>();
        base64Request.put("headers", List.of());
        base64Request.put("cookies", List.of());
        base64Request.put("queryParams", List.of());
        base64Request.put("requestBody", Map.of("type", "formData", "params", List.of(base64Param)));
        createTool("base64Tool", serviceId, "/base64", base64Request,
                Map.of("success", Map.of("type", "json")));

        Map<String, Object> urlParam = param("sourceUrl", "sourceUrl", "BLOB_URL", null, true, "url file");
        Map<String, Object> urlRequest = new LinkedHashMap<>();
        urlRequest.put("headers", List.of());
        urlRequest.put("cookies", List.of());
        urlRequest.put("queryParams", List.of());
        urlRequest.put("requestBody", Map.of("type", "formData", "params", List.of(urlParam)));
        createTool("urlTool", serviceId, "/url", urlRequest,
                Map.of("success", Map.of("type", "json")));

        // Missing padding is tolerated; blobConfig drives field/file/content-type.
        JsonNode unpadded = callTool("base64Tool", Map.of("file", "YQ"), "2025-06-18");
        assertThat(unpadded.get("isError").asBoolean()).isFalse();
        assertThat(REQUESTS).hasSize(1);
        String multipart = REQUESTS.get(0).bodyText();
        assertThat(multipart).contains("name=\"file\"; filename=\"a.txt\"",
                "Content-Type: text/plain", "\r\n\r\na\r\n--");

        JsonNode padded = callTool("base64Tool", Map.of("file", "aGVsbG8="), "2025-06-18");
        assertThat(padded.get("isError").asBoolean()).isFalse();
        assertThat(REQUESTS).hasSize(2);
        assertThat(REQUESTS.get(1).bodyText()).contains("\r\n\r\nhello\r\n--");

        int beforeInvalid = REQUESTS.size();
        JsonNode invalid = callTool("base64Tool", Map.of("file", "not base64!"), "2025-06-18");
        assertThat(invalid.get("isError").asBoolean()).isTrue();
        assertThat(invalid.get("content").get(0).get("text").asString()).contains("不是合法 base64");
        assertThat(REQUESTS).hasSize(beforeInvalid);

        // Size cap uses artifact.size_warn_mb; malformed input never reaches upstream.
        insertConfig(990321L, "TENANT", 1L, "artifact.size_warn_mb", "1", "INT");
        configService.invalidate(1L);
        JsonNode tooLarge = callTool("base64Tool", Map.of("file", "A".repeat(1_398_120)), "2025-06-18");
        assertThat(tooLarge.get("isError").asBoolean()).isTrue();
        assertThat(tooLarge.get("content").get(0).get("text").asString()).contains("大小上限");
        assertThat(REQUESTS).hasSize(beforeInvalid);

        // URL input: strict policy blocks loopback (port 80 allowed, private IP denied) and a non-allowlisted port.
        int beforeUrl = REQUESTS.size();
        JsonNode blocked = callTool("urlTool", Map.of("sourceUrl", "http://127.0.0.1/secret?token=abc123"),
                "2025-06-18");
        assertThat(blocked.get("isError").asBoolean()).isTrue();
        assertThat(blocked.get("content").get(0).get("text").asString()).contains("不允许");
        JsonNode badPort = callTool("urlTool", Map.of("sourceUrl", "http://93.184.216.34:8080/x"),
                "2025-06-18");
        assertThat(badPort.get("isError").asBoolean()).isTrue();
        assertThat(badPort.get("content").get(0).get("text").asString()).contains("端口");
        assertThat(REQUESTS).hasSize(beforeUrl);

        auditBatchWriter.flushNow();
        assertThat(count("SELECT COUNT(*) FROM mcp_operation_log WHERE source = 'MCP' AND action = 'BLOB_FETCH'"))
                .isEqualTo(2);
        assertThat(count("SELECT COUNT(*) FROM mcp_operation_log WHERE action = 'BLOB_FETCH'"
                + " AND result = 'FAIL' AND target_type = 'URL' AND target_name = '127.0.0.1/secret'"
                + " AND " + detailText() + " LIKE '%private_ip%'")).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM mcp_operation_log WHERE action = 'BLOB_FETCH'"
                + " AND result = 'FAIL' AND target_name = '93.184.216.34/x'"
                + " AND " + detailText() + " LIKE '%port%'")).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM mcp_operation_log WHERE action = 'BLOB_FETCH'"
                + " AND (target_name LIKE '%token%' OR target_name LIKE '%?%'"
                + " OR " + detailText() + " LIKE '%abc123%' OR " + detailText() + " LIKE '%token%')")).isZero();
        assertThat(count("SELECT COUNT(*) FROM mcp_operation_log WHERE action = 'BLOB_FETCH'"
                + " AND token_id IS NULL AND tool_id IS NOT NULL AND service_id IS NOT NULL"
                + " AND method = 'GET'")).isEqualTo(2);
    }

    // ---- 4. cleanup dispatch + file-first + config --------------------------

    @Test
    void cleanupDispatchesByStorageTypeDeletesFileBeforeRowAndIsCrossTenant() throws Exception {
        Instant past = clock.instant().minus(Duration.ofHours(2));
        Instant future = clock.instant().plus(Duration.ofHours(2));
        String key1 = localStorage.store(1L, 880001L, "one".getBytes(StandardCharsets.UTF_8));
        String key2 = localStorage.store(2L, 880002L, "two".getBytes(StandardCharsets.UTF_8));
        String keyKeep = localStorage.store(1L, 880005L, "keep".getBytes(StandardCharsets.UTF_8));
        insertArtifact(880001L, 1L, "LOCAL", key1, past);
        insertArtifact(880002L, 2L, "LOCAL", key2, past);
        insertArtifact(880003L, 1L, "S3", "s3://bucket/key-880003", past);
        insertArtifact(880004L, 1L, "LOCAL", "artifacts/1/19990101/880004", past);
        insertArtifact(880005L, 1L, "LOCAL", keyKeep, future);
        insertArtifact(880006L, 1L, "OTHER", "opaque://unknown", past);
        insertArtifact(880007L, 1L, "LOCAL", "../escape-880007", past);

        List<String> s3Deleted = new ArrayList<>();
        List<Integer> rowsVisibleDuringDelete = new ArrayList<>();
        ArtifactStorage fakeS3 = new ArtifactStorage() {
            @Override
            public String storageType() {
                return "S3";
            }

            @Override
            public String store(long tenantId, long artifactId, byte[] bytes) {
                throw new UnsupportedOperationException();
            }

            @Override
            public Optional<Path> open(String storageKey) {
                return Optional.empty();
            }

            @Override
            public void delete(String storageKey) {
                s3Deleted.add(storageKey);
                rowsVisibleDuringDelete.add(jdbc().queryForObject(
                        "SELECT COUNT(*) FROM mcp_artifact WHERE id = 880003", Integer.class));
            }
        };

        CleanupBatchExecutor.Result result =
                cleanupService.cleanupExpiredArtifacts(clock.instant(), List.of(localStorage, fakeS3));
        assertThat(result.deleted()).isEqualTo(4);
        assertThat(result.batches()).isEqualTo(1);

        // Expired LOCAL rows in both tenants are gone with their files; missing file is idempotent.
        assertThat(artifactCount(880001L)).isZero();
        assertThat(artifactCount(880002L)).isZero();
        assertThat(artifactCount(880004L)).isZero();
        assertThat(localStorage.open(key1)).isEmpty();
        assertThat(localStorage.open(key2)).isEmpty();
        // Non-expired row/file stays.
        assertThat(artifactCount(880005L)).isEqualTo(1);
        assertThat(localStorage.open(keyKeep)).isPresent();
        // S3 rows dispatch to the S3 handler and rows are deleted only after the file handler runs.
        assertThat(s3Deleted).containsExactly("s3://bucket/key-880003");
        assertThat(rowsVisibleDuringDelete).containsExactly(1);
        assertThat(artifactCount(880003L)).isZero();
        // Unknown storage types are never hardcoded to LOCAL; they stay for a future handler.
        assertThat(artifactCount(880006L)).isEqualTo(1);
        // A storage_key escaping the root is rejected; its row stays for manual investigation.
        assertThat(artifactCount(880007L)).isEqualTo(1);
    }

    // ---- helpers ------------------------------------------------------------

    private void insertArtifact(long id, long tenantId, String type, String storageKey, Instant expiresAt) {
        Timestamp ts = Timestamp.from(expiresAt);
        jdbc().update("INSERT INTO mcp_artifact (id, tenant_id, storage_type, storage_key, file_name,"
                        + " content_type, size_bytes, sha256, expires_at, download_count, created_at,"
                        + " updated_at, version) VALUES (?,?,?,?,?,?,?,?,?,0,?,?,0)",
                id, tenantId, type, storageKey, "f.bin", "application/octet-stream", 3L,
                "0".repeat(64), ts, ts, ts);
    }

    private int artifactCount(long id) {
        return jdbc().queryForObject("SELECT COUNT(*) FROM mcp_artifact WHERE id = ?", Integer.class, id);
    }

    private void insertConfig(long id, String scope, long tenantId, String key, String value, String type) {
        jdbc().update("INSERT INTO mcp_config (id, scope, tenant_id, config_key, value, value_type,"
                        + " created_at, updated_at, version) VALUES (?, ?, ?, ?, ?, ?,"
                        + " CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 0)",
                id, scope, tenantId, key, value, type);
    }

    private void awaitDownloadCount(long artifactId, int expected) throws Exception {
        long deadline = System.currentTimeMillis() + 5000L;
        int count = 0;
        while (System.currentTimeMillis() < deadline) {
            count = jdbc().queryForObject(
                    "SELECT download_count FROM mcp_artifact WHERE id = ?", Integer.class, artifactId);
            if (count >= expected) {
                break;
            }
            Thread.sleep(50L);
        }
        assertThat(count).isEqualTo(expected);
    }

    private static void assertEmpty404(Response response) {
        assertThat(response.statusCode()).isEqualTo(404);
        assertThat(response.asString()).isEmpty();
    }

    private static String queryParam(URI uri, String name) {
        for (String part : uri.getRawQuery().split("&")) {
            int eq = part.indexOf('=');
            if (eq > 0 && part.substring(0, eq).equals(name)) {
                return part.substring(eq + 1);
            }
        }
        throw new AssertionError("missing query param " + name + " in " + uri);
    }

    private static void deleteRecursively(Path path) throws IOException {
        if (!Files.exists(path)) {
            return;
        }
        try (var walk = Files.walk(path)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                    // best effort cleanup in tests
                }
            });
        }
    }

    private static String detailText() {
        return "postgresql".equals(TEST_DIALECT) ? "CAST(detail_json AS TEXT)" : "CAST(detail_json AS CHAR)";
    }

    private int count(String sql) {
        Integer value = jdbc().queryForObject(sql, Integer.class);
        return value == null ? 0 : value;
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
                .header("Host", "localhost:" + port)
                .content(JSON.writeValueAsString(body));
        if (versionHeader != null) {
            builder.header("MCP-Protocol-Version", versionHeader);
        }
        MvcResult result = mockMvc.perform(builder).andReturn();
        assertThat(result.getResponse().getStatus())
                .as(result.getResponse().getContentAsString()).isEqualTo(200);
        JsonNode root = JSON.readTree(result.getResponse().getContentAsString());
        assertThat(root.has("result")).as(root.toString()).isTrue();
        return root.get("result");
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

    private static JsonNode body(MvcResult result) {
        try {
            return JSON.readTree(result.getResponse().getContentAsString());
        } catch (Exception ex) {
            throw new AssertionError("not JSON: " + ex.getMessage(), ex);
        }
    }
}
