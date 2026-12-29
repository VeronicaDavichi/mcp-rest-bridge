package com.veronicadavichi.mcprestbridge.modules.apifox.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.veronicadavichi.mcprestbridge.common.BizException;
import com.veronicadavichi.mcprestbridge.common.ErrorCode;
import com.veronicadavichi.mcprestbridge.config.StartupGuard;
import com.veronicadavichi.mcprestbridge.modules.apifox.client.ApifoxApiClient;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.env.MockEnvironment;

class ApifoxServiceTest {

    private static final String ENV_TOKEN = "apifox-server-env-token";

    @TempDir
    Path storageRoot;

    private HttpServer server;
    private final AtomicReference<String> authorization = new AtomicReference<>();
    private final AtomicInteger hits = new AtomicInteger();

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.setExecutor(Executors.newCachedThreadPool(r -> {
            Thread thread = new Thread(r);
            thread.setDaemon(true);
            return thread;
        }));
        server.start();
    }

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    private void handle(HttpExchange exchange) throws IOException {
        hits.incrementAndGet();
        authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
        byte[] body = "{\"success\":true,\"data\":[]}".getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, body.length);
        exchange.getResponseBody().write(body);
        exchange.close();
    }

    private ApifoxService service(String envToken) {
        Map<String, String> env = new LinkedHashMap<>();
        env.put("MCP_DB_DIALECT", "mysql");
        env.put("MCP_DB_URL", "jdbc:mysql://localhost:3306/mcp_bridge?connectionTimeZone=UTC");
        env.put("MCP_DB_USERNAME", "mcpbridge");
        env.put("MCP_DB_PASSWORD", "db-password");
        env.put("MCP_REDIS_HOST", "localhost");
        env.put("SNOWFLAKE_WORKER_ID", "1");
        env.put("MCP_JWT_SECRET", "0123456789abcdef0123456789abcdef");
        env.put("MCP_STORAGE_LOCAL_ROOT", storageRoot.toString());
        env.put("MCP_APIFOX_API_BASE_URL", "http://127.0.0.1:" + server.getAddress().getPort());
        env.put("MCP_APIFOX_TIMEOUT_MS", "2000");
        if (envToken != null) {
            env.put("MCP_APIFOX_ACCESS_TOKEN", envToken);
        }
        MockEnvironment environment = new MockEnvironment();
        env.forEach(environment::setProperty);
        StartupGuard guard = new StartupGuard(environment, env.keySet());
        guard.afterPropertiesSet();
        return new ApifoxService(new ApifoxApiClient(guard), guard);
    }

    @Test
    void usesServerEnvTokenWhenHeaderMissingAndHeaderTakesPrecedence() {
        ApifoxService service = service(ENV_TOKEN);

        assertThat(service.listProjects(null)).isEmpty();
        assertThat(authorization.get()).isEqualTo("Bearer " + ENV_TOKEN);

        assertThat(service.listProjects("header-token")).isEmpty();
        assertThat(authorization.get()).isEqualTo("Bearer header-token");
    }

    @Test
    void rejectsMissingOrMalformedTokenWithoutCallingUpstream() {
        ApifoxService service = service(null);

        assertThatThrownBy(() -> service.listProjects(null))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.errorCode()).isEqualTo(ErrorCode.VALIDATION_ERROR);
                    assertThat(ex.getMessage()).isEqualTo("缺少 Apifox 访问令牌");
                    assertThat(ex.data().toString()).contains("accessToken");
                });
        assertThatThrownBy(() -> service.listProjects("bad token"))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.errorCode()).isEqualTo(ErrorCode.VALIDATION_ERROR);
                    assertThat(ex.getMessage()).isEqualTo("Apifox 访问令牌格式非法");
                });
        assertThat(hits.get()).isZero();
    }
}
