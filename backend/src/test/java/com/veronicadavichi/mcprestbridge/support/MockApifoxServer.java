package com.veronicadavichi.mcprestbridge.support;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Shared mock Apifox Open API server for integration tests. Each test resets
 * and registers only the paths it needs; the server never touches the network.
 */
public final class MockApifoxServer {

    public record Capture(
            String method,
            String path,
            String query,
            String authorization,
            String apiVersion,
            String projectId,
            String branchId,
            String body) {
    }

    private record MockResponse(int status, String body) {
    }

    private final HttpServer server;
    private final ExecutorService executor;
    private final Map<String, MockResponse> responses = new ConcurrentHashMap<>();
    private final Map<String, Capture> captures = new ConcurrentHashMap<>();
    private final Map<String, AtomicInteger> hits = new ConcurrentHashMap<>();

    private MockApifoxServer(HttpServer server, ExecutorService executor) {
        this.server = server;
        this.executor = executor;
    }

    public static MockApifoxServer start() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            ExecutorService executor = Executors.newCachedThreadPool(r -> {
                Thread thread = new Thread(r);
                thread.setDaemon(true);
                return thread;
            });
            MockApifoxServer mock = new MockApifoxServer(server, executor);
            server.createContext("/", mock::handle);
            server.setExecutor(executor);
            server.start();
            return mock;
        } catch (IOException ex) {
            throw new IllegalStateException("Unable to start mock Apifox server", ex);
        }
    }

    public void stop() {
        server.stop(0);
        executor.shutdownNow();
    }

    public String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    public void reset() {
        responses.clear();
        captures.clear();
        hits.clear();
    }

    public void respond(String method, String path, int status, String body) {
        responses.put(method + " " + path, new MockResponse(status, body));
    }

    public Capture capture(String method, String path) {
        return captures.get(method + " " + path);
    }

    public int hitCount() {
        return hits.values().stream().mapToInt(AtomicInteger::get).sum();
    }

    private void handle(HttpExchange exchange) throws IOException {
        String method = exchange.getRequestMethod();
        String path = exchange.getRequestURI().getPath();
        String key = method + " " + path;
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        captures.put(key, new Capture(
                method,
                path,
                exchange.getRequestURI().getRawQuery(),
                exchange.getRequestHeaders().getFirst("Authorization"),
                exchange.getRequestHeaders().getFirst("X-Apifox-Api-Version"),
                exchange.getRequestHeaders().getFirst("X-Project-Id"),
                exchange.getRequestHeaders().getFirst("X-Branch-Id"),
                body));
        hits.computeIfAbsent(key, k -> new AtomicInteger()).incrementAndGet();
        MockResponse response = responses.getOrDefault(
                key, new MockResponse(404, "{\"success\":false,\"errorMessage\":\"not mocked\"}"));
        byte[] bytes = response.body().getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(response.status(), bytes.length);
        try {
            exchange.getResponseBody().write(bytes);
        } catch (IOException ignored) {
            // Client may abort an oversized response by design.
        } finally {
            exchange.close();
        }
    }
}
