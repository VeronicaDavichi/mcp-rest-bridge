package com.veronicadavichi.mcprestbridge.artifacts.security;

import static org.assertj.core.api.Assertions.assertThat;

import com.veronicadavichi.mcprestbridge.infra.service.AuditBatchWriter;
import com.veronicadavichi.mcprestbridge.modules.config.service.ConfigService;
import com.veronicadavichi.mcprestbridge.support.AbstractIntegrationTest;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import com.veronicadavichi.mcprestbridge.artifacts.dto.BlobFetchContext;
import com.veronicadavichi.mcprestbridge.artifacts.dto.FetchedBlob;
import com.veronicadavichi.mcprestbridge.artifacts.security.SsrfGuard;

/**
 * Persists a successful BLOB_FETCH event through the real audit writer. The
 * test-mode fetcher uses loopback-only policy injection; production wiring is
 * strict (see {@link UrlBlobFetcherTest}).
 */
class ArtifactBlobFetchIntegrationTest extends AbstractIntegrationTest {

    private static HttpServer upstream;
    private static int upstreamPort;
    private static final AtomicReference<String> USER_AGENT = new AtomicReference<>();
    private static final AtomicReference<String> AUTHORIZATION = new AtomicReference<>();

    @Autowired
    private AuditBatchWriter auditBatchWriter;
    @Autowired
    private ConfigService configService;
    @Autowired
    private Clock clock;

    @BeforeAll
    static void startUpstream() throws IOException {
        upstream = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        upstream.createContext("/blob", exchange -> {
            USER_AGENT.set(exchange.getRequestHeaders().getFirst("User-Agent"));
            AUTHORIZATION.set(exchange.getRequestHeaders().getFirst("Authorization"));
            byte[] body = "artifact-blob-bytes".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/octet-stream");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        upstream.start();
        upstreamPort = upstream.getAddress().getPort();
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
        jdbc().update("DELETE FROM mcp_operation_log");
        USER_AGENT.set(null);
        AUTHORIZATION.set(null);
    }

    @Test
    void successfulDownloadPersistsBlobFetchAuditWithoutQueryOrCredentials() throws Exception {
        SsrfGuard guard = SsrfGuard.allowingLoopbackForTests(List.of(upstreamPort),
                host -> List.of(InetAddress.getByName("127.0.0.1")));
        UrlBlobFetcher fetcher = new UrlBlobFetcher(guard, configService, auditBatchWriter, clock);
        FetchedBlob blob = fetcher.fetch(
                "http://127.0.0.1:" + upstreamPort + "/blob?token=super-secret#fragment",
                new BlobFetchContext(1L, 77L, 88L, 99L));
        assertThat(blob.bytes()).isEqualTo("artifact-blob-bytes".getBytes(StandardCharsets.UTF_8));
        assertThat(blob.httpStatus()).isEqualTo(200);
        assertThat(USER_AGENT.get()).isEqualTo("mcp-rest-bridge/0.1.0");
        assertThat(AUTHORIZATION.get()).isNull();

        auditBatchWriter.flushNow();
        String detail = "postgresql".equals(TEST_DIALECT)
                ? "CAST(detail_json AS TEXT)" : "CAST(detail_json AS CHAR)";
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_operation_log WHERE source = 'MCP' AND action = 'BLOB_FETCH'"
                        + " AND result = 'SUCCESS' AND target_type = 'URL'"
                        + " AND target_name = '127.0.0.1/blob'"
                        + " AND token_id = 77 AND tool_id = 88 AND service_id = 99"
                        + " AND method = 'GET' AND " + detail + " LIKE '%httpStatus%'"
                        + " AND " + detail + " LIKE '%bytes%'", Integer.class)).isEqualTo(1);
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_operation_log WHERE action = 'BLOB_FETCH'"
                        + " AND (target_name LIKE '%token%' OR target_name LIKE '%?%'"
                        + " OR " + detail + " LIKE '%super-secret%' OR " + detail + " LIKE '%token%')",
                Integer.class)).isZero();
    }
}
