package com.veronicadavichi.mcprestbridge.artifacts.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.veronicadavichi.mcprestbridge.infra.service.AuditBatchWriter;
import com.veronicadavichi.mcprestbridge.infra.dto.AuditEvent;
import com.veronicadavichi.mcprestbridge.mcp.runtime.ToolCallException;
import com.veronicadavichi.mcprestbridge.modules.config.service.ConfigService;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import com.veronicadavichi.mcprestbridge.artifacts.dto.BlobFetchContext;
import com.veronicadavichi.mcprestbridge.artifacts.dto.FetchedBlob;
import com.veronicadavichi.mcprestbridge.artifacts.security.HostResolver;
import com.veronicadavichi.mcprestbridge.artifacts.security.SsrfGuard;
import com.veronicadavichi.mcprestbridge.artifacts.service.BlobResolver;

class UrlBlobFetcherTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-29T00:00:00Z"), ZoneOffset.UTC);
    private static final AtomicInteger FILE_HITS = new AtomicInteger();
    private static final AtomicInteger SECRET_HITS = new AtomicInteger();
    private static final AtomicInteger BIG_HITS = new AtomicInteger();
    private static HttpServer server;
    private static int port;

    private ConfigService configService;
    private AuditBatchWriter audit;

    @BeforeAll
    static void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", UrlBlobFetcherTest::handle);
        server.setExecutor(Executors.newCachedThreadPool());
        server.start();
        port = server.getAddress().getPort();
    }

    @AfterAll
    static void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    private static void handle(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        try {
            switch (path) {
                case "/file" -> {
                    FILE_HITS.incrementAndGet();
                    byte[] body = "hello-blob".getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().add("Content-Type", "text/plain; charset=utf-8");
                    exchange.getResponseHeaders().add("Content-Disposition", "attachment; filename=\"note.txt\"");
                    respond(exchange, 200, body);
                }
                case "/redirect" -> {
                    exchange.getResponseHeaders().add("Location", "http://127.0.0.1:" + port + "/secret");
                    respond(exchange, 302, new byte[0]);
                }
                case "/secret" -> {
                    SECRET_HITS.incrementAndGet();
                    respond(exchange, 200, "secret".getBytes(StandardCharsets.UTF_8));
                }
                case "/big" -> {
                    BIG_HITS.incrementAndGet();
                    byte[] body = new byte[1024 * 1024 + 1];
                    try {
                        respond(exchange, 200, body);
                    } catch (IOException ignored) {
                        // Client aborts as soon as the cap is exceeded.
                    }
                }
                case "/slow" -> {
                    try {
                        Thread.sleep(1500L);
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    }
                    try {
                        respond(exchange, 200, "late".getBytes(StandardCharsets.UTF_8));
                    } catch (IOException ignored) {
                        // Call already timed out.
                    }
                }
                default -> respond(exchange, 404, new byte[0]);
            }
        } finally {
            exchange.close();
        }
    }

    private static void respond(HttpExchange exchange, int status, byte[] body) throws IOException {
        exchange.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
        if (body.length > 0) {
            exchange.getResponseBody().write(body);
        }
    }

    @BeforeEach
    void reset() {
        FILE_HITS.set(0);
        SECRET_HITS.set(0);
        BIG_HITS.set(0);
        configService = mock(ConfigService.class);
        audit = mock(AuditBatchWriter.class);
        when(configService.artifactSizeWarnMb(1L)).thenReturn(1);
    }

    private SsrfGuard allowLocalhost() {
        return SsrfGuard.allowingLoopbackForTests(List.of(port),
                host -> List.of(InetAddress.getByName("127.0.0.1")));
    }

    private UrlBlobFetcher fetcher(SsrfGuard guard, long callTimeoutMs) {
        return new UrlBlobFetcher(guard, configService, audit, CLOCK, 500L, callTimeoutMs);
    }

    private AuditEvent capturedAudit() {
        ArgumentCaptor<AuditEvent> captor = ArgumentCaptor.forClass(AuditEvent.class);
        verify(audit).submit(captor.capture());
        return captor.getValue();
    }

    @Test
    void downloadsOnceWithPinnedDnsAndAuditsHostPathWithoutQuery() {
        AtomicInteger dnsCalls = new AtomicInteger();
        HostResolver pinningResolver = host -> List.of(InetAddress.getByName(
                dnsCalls.getAndIncrement() == 0 ? "127.0.0.1" : "127.0.0.2"));
        SsrfGuard guard = SsrfGuard.allowingLoopbackForTests(List.of(port), pinningResolver);
        UrlBlobFetcher fetcher = fetcher(guard, 2000L);
        FetchedBlob blob = fetcher.fetch(
                "http://127.0.0.1:" + port + "/file?token=secret#frag",
                new BlobFetchContext(1L, 2L, 3L, 4L));
        assertThat(blob.bytes()).isEqualTo("hello-blob".getBytes(StandardCharsets.UTF_8));
        assertThat(blob.contentType()).isEqualTo("text/plain");
        assertThat(blob.fileName()).isEqualTo("note.txt");
        assertThat(blob.httpStatus()).isEqualTo(200);
        assertThat(FILE_HITS).hasValue(1);
        assertThat(dnsCalls).hasValue(1);

        AuditEvent event = capturedAudit();
        assertThat(event.getAction()).isEqualTo("BLOB_FETCH");
        assertThat(event.getSource()).isEqualTo("MCP");
        assertThat(event.getResult()).isEqualTo("SUCCESS");
        assertThat(event.getTargetType()).isEqualTo("URL");
        assertThat(event.getTargetName()).isEqualTo("127.0.0.1/file");
        assertThat(event.getTokenId()).isEqualTo(2L);
        assertThat(event.getToolId()).isEqualTo(3L);
        assertThat(event.getServiceId()).isEqualTo(4L);
        assertThat(event.getDetail()).containsEntry("host", "127.0.0.1")
                .containsEntry("path", "/file").containsEntry("httpStatus", 200)
                .containsEntry("bytes", 10L);
        assertThat(event.getDetail().toString()).doesNotContain("secret", "token", "frag");
        assertThat(event.getTargetName()).doesNotContain("?");
    }

    @Test
    void redirectsAreRejectedAndTheLocationTargetIsNeverContacted() {
        UrlBlobFetcher fetcher = fetcher(allowLocalhost(), 2000L);
        assertThatThrownBy(() -> fetcher.fetch(
                "http://127.0.0.1:" + port + "/redirect?token=secret",
                new BlobFetchContext(1L, null, null, null)))
                .isInstanceOf(ToolCallException.class)
                .hasMessageContaining("重定向");
        assertThat(SECRET_HITS).hasValue(0);
        AuditEvent event = capturedAudit();
        assertThat(event.getResult()).isEqualTo("FAIL");
        assertThat(event.getDetail()).containsEntry("reason", "redirect")
                .containsEntry("httpStatus", 302);
        assertThat(event.getTargetName()).doesNotContain("token", "?");
    }

    @Test
    void oversizedBodiesAreRejectedWithoutTruncationOrDiskWrites() {
        UrlBlobFetcher fetcher = fetcher(allowLocalhost(), 3000L);
        assertThatThrownBy(() -> fetcher.fetch(
                "http://127.0.0.1:" + port + "/big?secret=1",
                new BlobFetchContext(1L, null, null, null)))
                .isInstanceOf(ToolCallException.class)
                .hasMessageContaining("大小上限");
        assertThat(BIG_HITS).hasValue(1);
        AuditEvent event = capturedAudit();
        assertThat(event.getResult()).isEqualTo("FAIL");
        assertThat(event.getDetail()).containsEntry("reason", "too_large")
                .doesNotContainKey("bytes");
        assertThat(event.getDetail().toString()).doesNotContain("secret");
    }

    @Test
    void callTimeoutIsReportedAndAudited() {
        UrlBlobFetcher fetcher = fetcher(allowLocalhost(), 400L);
        assertThatThrownBy(() -> fetcher.fetch(
                "http://127.0.0.1:" + port + "/slow",
                new BlobFetchContext(1L, null, null, null)))
                .isInstanceOf(ToolCallException.class)
                .hasMessageContaining("超时");
        AuditEvent event = capturedAudit();
        assertThat(event.getResult()).isEqualTo("FAIL");
        assertThat(event.getDetail()).containsEntry("reason", "timeout");
    }

    @Test
    void strictPolicyRejectsLoopbackBeforeAnyHttpRequest() {
        SsrfGuard strict = SsrfGuard.production(List.of(port));
        UrlBlobFetcher fetcher = fetcher(strict, 2000L);
        assertThatThrownBy(() -> fetcher.fetch(
                "http://127.0.0.1:" + port + "/file?token=secret",
                new BlobFetchContext(1L, null, null, null)))
                .isInstanceOf(ToolCallException.class)
                .hasMessageContaining("不允许");
        assertThat(FILE_HITS).hasValue(0);
        AuditEvent event = capturedAudit();
        assertThat(event.getResult()).isEqualTo("FAIL");
        assertThat(event.getDetail()).containsEntry("reason", "private_ip");
        assertThat(event.getTargetName()).isEqualTo("127.0.0.1/file");
        assertThat(event.getDetail().toString()).doesNotContain("secret");
    }

    @Test
    void userinfoIsRejectedAndNeverAppearsInAudit() {
        SsrfGuard strict = SsrfGuard.production(List.of(port));
        UrlBlobFetcher fetcher = fetcher(strict, 2000L);
        assertThatThrownBy(() -> fetcher.fetch(
                "http://alice:super-secret@127.0.0.1:" + port + "/file?token=query-secret",
                new BlobFetchContext(1L, null, null, null)))
                .isInstanceOf(ToolCallException.class)
                .hasMessageContaining("用户信息");
        assertThat(FILE_HITS).hasValue(0);
        AuditEvent event = capturedAudit();
        assertThat(event.getResult()).isEqualTo("FAIL");
        assertThat(event.getDetail()).containsEntry("reason", "userinfo");
        assertThat(event.getTargetName()).isEqualTo("127.0.0.1/file");
        assertThat(event.getTargetName() + event.getDetail().toString())
                .doesNotContain("alice", "super-secret", "query-secret", "token");
    }

    @Test
    void base64ResolverIsStrictButToleratesMissingPaddingAndEnforcesSize() {
        BlobResolver resolver = new BlobResolver(configService, mock(UrlBlobFetcher.class));
        assertThat(resolver.decodeBase64("YQ", 1L)).containsExactly((byte) 'a');
        assertThat(resolver.decodeBase64("aGVsbG8=", 1L))
                .isEqualTo("hello".getBytes(StandardCharsets.UTF_8));
        assertThatThrownBy(() -> resolver.decodeBase64("not base64!", 1L))
                .isInstanceOf(ToolCallException.class).hasMessageContaining("不是合法 base64");
        assertThatThrownBy(() -> resolver.decodeBase64("YWJj\n", 1L))
                .isInstanceOf(ToolCallException.class).hasMessageContaining("不是合法 base64");
        String oversized = Base64.getEncoder().encodeToString(new byte[1024 * 1024 + 1]);
        assertThatThrownBy(() -> resolver.decodeBase64(oversized, 1L))
                .isInstanceOf(ToolCallException.class).hasMessageContaining("大小上限");
    }
}
