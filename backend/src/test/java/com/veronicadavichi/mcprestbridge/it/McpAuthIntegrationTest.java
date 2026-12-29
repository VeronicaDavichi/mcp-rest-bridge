package com.veronicadavichi.mcprestbridge.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.veronicadavichi.mcprestbridge.config.JacksonConfig;
import com.veronicadavichi.mcprestbridge.modules.config.service.ConfigService;
import com.veronicadavichi.mcprestbridge.support.AbstractJwtIntegrationTest;
import jakarta.servlet.http.Cookie;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Cross-layer 006 checks in jwt mode: api-key-only MCP auth, token-scope
 * visibility, negotiated-version cache/DB fallback, dialect cap hot toggle,
 * X-MCP-Effective-Version and form-2/form-3 call visibility.
 */
class McpAuthIntegrationTest extends AbstractJwtIntegrationTest {

    private static final JsonMapper JSON = JacksonConfig.mapperForTests();
    private static final String ACCEPT_BOTH = "application/json, text/event-stream";
    private static final String KEY_PREFIX = "mcp:negotiated:";

    @Autowired
    private StringRedisTemplate redis;

    @Autowired
    private ConfigService configService;

    @Test
    void apiKeyScopeVersionCacheDbFallbackDialectToggleAndCallVisibility() throws Exception {
        String root = loginToken("default", ROOT_USERNAME, ROOT_PASSWORD);
        String serviceA = createService(root, "Svc A", "svca");
        String serviceB = createService(root, "Svc B", "svcb");
        createTool(root, "toolA", serviceA, "/a");
        createTool(root, "toolB", serviceB, "/b");

        JsonNode createdKey = createKey(root, "scope-key");
        String apiKey = createdKey.get("token").asString();
        String keyId = createdKey.get("apiKey").get("id").asString();
        MvcResult whitelist = authPut(root, "/api/v1/access/api-keys/" + keyId + "/services",
                Map.of("scopeMode", "WHITELIST", "serviceIds", List.of(serviceA)));
        assertThat(whitelist.getResponse().getStatus()).isEqualTo(200);

        // MCP accepts only api-key; cookie JWT and missing auth are 401, cross-origin is 403.
        MvcResult noAuth = mockMvc.perform(post("/mcp")
                        .contentType(MediaType.APPLICATION_JSON).header("Accept", ACCEPT_BOTH)
                        .content("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}"))
                .andReturn();
        assertThat(noAuth.getResponse().getStatus()).isEqualTo(401);
        assertThat(body(noAuth).get("error").get("code").asInt()).isEqualTo(-32001);
        MvcResult cookieOnly = mockMvc.perform(post("/mcp")
                        .contentType(MediaType.APPLICATION_JSON).header("Accept", ACCEPT_BOTH)
                        .cookie(new Cookie("mcp_console_jwt", root))
                        .content("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}"))
                .andReturn();
        assertThat(cookieOnly.getResponse().getStatus()).isEqualTo(401);
        MvcResult crossOrigin = mockMvc.perform(post("/mcp")
                        .contentType(MediaType.APPLICATION_JSON).header("Accept", ACCEPT_BOTH)
                        .header("Authorization", "Bearer " + apiKey)
                        .header("Origin", "http://evil.test")
                        .content("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}"))
                .andReturn();
        assertThat(crossOrigin.getResponse().getStatus()).isEqualTo(403);
        assertThat(body(crossOrigin).get("error").get("code").asInt()).isEqualTo(-32003);

        // Form 2 initialize negotiates 2025-11-25 and warms the token cache.
        MvcResult init = legacy(apiKey, initialize("2025-11-25"));
        assertThat(init.getResponse().getStatus()).isEqualTo(200);
        assertThat(body(init).get("result").get("protocolVersion").asString()).isEqualTo("2025-11-25");
        assertThat(body(init).get("result").get("capabilities").get("tools").get("listChanged").asBoolean())
                .isFalse();
        assertThat(init.getResponse().getHeader("X-MCP-Effective-Version")).isEqualTo("2025-06-18");
        assertThat(init.getResponse().getHeader("Mcp-Session-Id")).isNull();
        assertThat(redis.opsForValue().get(KEY_PREFIX + keyId)).isEqualTo("2025-11-25");
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_negotiated_version WHERE token_id = ?", Integer.class,
                Long.parseLong(keyId))).isEqualTo(1);

        // Missing version header uses the cache, so 2025-11-25 is not downgraded to 2025-03-26.
        MvcResult cachedList = legacy(apiKey, "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}");
        assertThat(cachedList.getResponse().getStatus()).isEqualTo(200);
        assertThat(cachedList.getResponse().getHeader("X-MCP-Effective-Version")).isEqualTo("2025-06-18");
        assertThat(toolNames(cachedList)).containsExactly("toolA");

        // A version header updates the cache; a later headerless request keeps 2025-06-18.
        MvcResult headerList = legacy(apiKey, "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/list\"}",
                "MCP-Protocol-Version", "2025-06-18");
        assertThat(headerList.getResponse().getHeader("X-MCP-Effective-Version")).isEqualTo("2025-06-18");
        assertThat(redis.opsForValue().get(KEY_PREFIX + keyId)).isEqualTo("2025-06-18");
        MvcResult afterHeader = legacy(apiKey, "{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"tools/list\"}");
        assertThat(afterHeader.getResponse().getHeader("X-MCP-Effective-Version")).isEqualTo("2025-06-18");

        // Redis failure fallback: delete the Redis entry, the DB row still supplies the version.
        redis.delete(KEY_PREFIX + keyId);
        MvcResult dbFallback = legacy(apiKey, "{\"jsonrpc\":\"2.0\",\"id\":5,\"method\":\"tools/list\"}");
        assertThat(dbFallback.getResponse().getHeader("X-MCP-Effective-Version")).isEqualTo("2025-06-18");

        // TTL expiry: an expired DB row + missing Redis key falls back to 2025-03-26.
        jdbc().update("UPDATE mcp_negotiated_version SET expires_at = ? WHERE token_id = ?",
                Timestamp.from(Instant.now().minusSeconds(60)), Long.parseLong(keyId));
        redis.delete(KEY_PREFIX + keyId);
        MvcResult expiredCache = legacy(apiKey, "{\"jsonrpc\":\"2.0\",\"id\":6,\"method\":\"tools/list\"}");
        assertThat(expiredCache.getResponse().getHeader("X-MCP-Effective-Version")).isEqualTo("2025-03-26");
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_negotiated_version WHERE token_id = ?", Integer.class,
                Long.parseLong(keyId))).isZero();

        // Re-warm with 2025-11-25, then turn the dialect cap off: effective becomes 2025-03-26.
        assertThat(legacy(apiKey, initialize("2025-11-25")).getResponse().getStatus()).isEqualTo(200);
        jdbc().update("INSERT INTO mcp_config (id, scope, tenant_id, config_key, value, value_type,"
                + " created_at, updated_at, version) VALUES (?, 'TENANT', 1, ?, ?, 'BOOL',"
                + " CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 0)",
                990101L, "mcp.file_interface_enabled", "false");
        configService.invalidate(1L);
        MvcResult capped = legacy(apiKey, "{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"tools/list\"}");
        assertThat(capped.getResponse().getStatus()).isEqualTo(200);
        assertThat(capped.getResponse().getHeader("X-MCP-Effective-Version")).isEqualTo("2025-03-26");
        MvcResult modernCapped = modern(apiKey, "server/discover", Map.of(), null);
        assertThat(modernCapped.getResponse().getStatus()).isEqualTo(200);
        assertThat(modernCapped.getResponse().getHeader("X-MCP-Effective-Version")).isEqualTo("2025-03-26");
        assertThat(body(modernCapped).get("result").get("capabilities").get("tools").get("listChanged")
                .asBoolean()).isFalse();

        // Hot re-enable: the same requests immediately see 2025-06-18 again.
        jdbc().update("UPDATE mcp_config SET value = 'true' WHERE id = 990101");
        configService.invalidate(1L);
        MvcResult reenabled = legacy(apiKey, "{\"jsonrpc\":\"2.0\",\"id\":8,\"method\":\"tools/list\"}",
                "MCP-Protocol-Version", "2025-11-25");
        assertThat(reenabled.getResponse().getHeader("X-MCP-Effective-Version")).isEqualTo("2025-06-18");
        MvcResult modernDiscover = modern(apiKey, "server/discover", Map.of(), null);
        assertThat(modernDiscover.getResponse().getHeader("X-MCP-Effective-Version")).isEqualTo("2025-06-18");
        assertThat(redis.opsForValue().get(KEY_PREFIX + keyId)).isEqualTo("2026-07-28");

        // Token scope filters tools/list for both eras; out-of-scope calls are 403/-32003.
        MvcResult modernList = modern(apiKey, "tools/list", Map.of(), null);
        assertThat(modernList.getResponse().getStatus()).isEqualTo(200);
        assertThat(toolNames(modernList)).containsExactly("toolA");
        JsonNode modernResult = body(modernList).get("result");
        assertThat(modernResult.get("ttlMs").asLong()).isEqualTo(60000);
        assertThat(modernResult.get("cacheScope").asString()).isEqualTo("private");
        assertThat(modernResult.get("resultType").asString()).isEqualTo("complete");

        MvcResult forbiddenModern = modern(apiKey, "tools/call",
                Map.of("name", "toolB", "arguments", Map.of()), "toolB");
        assertThat(forbiddenModern.getResponse().getStatus()).isEqualTo(403);
        assertThat(body(forbiddenModern).get("error").get("code").asInt()).isEqualTo(-32003);
        MvcResult forbiddenLegacy = legacy(apiKey,
                "{\"jsonrpc\":\"2.0\",\"id\":9,\"method\":\"tools/call\","
                        + "\"params\":{\"name\":\"toolB\",\"arguments\":{}}}");
        assertThat(forbiddenLegacy.getResponse().getStatus()).isEqualTo(403);
        assertThat(body(forbiddenLegacy).get("error").get("code").asInt()).isEqualTo(-32003);

        MvcResult callModern = modern(apiKey, "tools/call",
                Map.of("name", "toolA", "arguments", Map.of()), "toolA");
        assertThat(callModern.getResponse().getStatus()).isEqualTo(200);
        assertThat(body(callModern).get("result").get("resultType").asString()).isEqualTo("complete");
        assertThat(body(callModern).get("result").get("content").isArray()).isTrue();
        MvcResult callLegacy = legacy(apiKey,
                "{\"jsonrpc\":\"2.0\",\"id\":10,\"method\":\"tools/call\","
                        + "\"params\":{\"name\":\"toolA\",\"arguments\":{}}}");
        assertThat(callLegacy.getResponse().getStatus()).isEqualTo(200);
        assertThat(body(callLegacy).get("result").get("content").isArray()).isTrue();
        assertThat(body(callLegacy).get("result").has("resultType")).isFalse();

        // An ALL-scope key sees both tools (visibility is per-token, not per-tenant capability).
        JsonNode allKey = createKey(root, "all-key");
        String allToken = allKey.get("token").asString();
        MvcResult allList = legacy(allToken, "{\"jsonrpc\":\"2.0\",\"id\":11,\"method\":\"tools/list\"}");
        assertThat(toolNames(allList)).containsExactly("toolA", "toolB");
    }

    private static List<String> toolNames(MvcResult result) {
        JsonNode tools = body(result).get("result").get("tools");
        java.util.ArrayList<String> names = new java.util.ArrayList<>();
        tools.forEach(tool -> names.add(tool.get("name").asString()));
        return names;
    }

    private static String initialize(String version) {
        return "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{"
                + "\"protocolVersion\":\"" + version + "\",\"capabilities\":{},"
                + "\"clientInfo\":{\"name\":\"auth-test\",\"version\":\"1\"}}}";
    }

    private MvcResult legacy(String apiKey, String body, String... headers) throws Exception {
        var builder = post("/mcp").contentType(MediaType.APPLICATION_JSON)
                .header("Accept", ACCEPT_BOTH)
                .header("Authorization", "Bearer " + apiKey)
                .content(body);
        for (int i = 0; i + 1 < headers.length; i += 2) {
            builder.header(headers[i], headers[i + 1]);
        }
        return mockMvc.perform(builder).andReturn();
    }

    private MvcResult modern(String apiKey, String method, Map<String, Object> params, String toolName)
            throws Exception {
        LinkedHashMap<String, Object> envelope = new LinkedHashMap<>(params);
        envelope.put("_meta", Map.of(
                "io.modelcontextprotocol/protocolVersion", "2026-07-28",
                "io.modelcontextprotocol/clientCapabilities", Map.of()));
        LinkedHashMap<String, Object> body = new LinkedHashMap<>();
        body.put("jsonrpc", "2.0");
        body.put("id", 1);
        body.put("method", method);
        body.put("params", envelope);
        var builder = post("/mcp").contentType(MediaType.APPLICATION_JSON)
                .header("Accept", ACCEPT_BOTH)
                .header("Authorization", "Bearer " + apiKey)
                .header("MCP-Protocol-Version", "2026-07-28")
                .header("Mcp-Method", method)
                .content(JSON.writeValueAsString(body));
        if (toolName != null) {
            builder.header("Mcp-Name", toolName);
        }
        return mockMvc.perform(builder).andReturn();
    }

    private JsonNode createKey(String root, String name) throws Exception {
        MvcResult result = authPost(root, "/api/v1/access/api-keys", Map.of("name", name));
        assertThat(result.getResponse().getStatus())
                .as(result.getResponse().getContentAsString()).isEqualTo(200);
        return body(result).get("data");
    }

    private MvcResult authPost(String token, String path, Object payload) throws Exception {
        return mockMvc.perform(post(path)
                .header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(JSON.writeValueAsString(payload))).andReturn();
    }

    private MvcResult authPut(String token, String path, Object payload) throws Exception {
        return mockMvc.perform(put(path)
                .header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(JSON.writeValueAsString(payload))).andReturn();
    }

    private String createService(String root, String name, String shortName) throws Exception {
        Map<String, Object> service = new LinkedHashMap<>();
        service.put("name", name);
        service.put("shortName", shortName);
        service.put("urlPrefix", "http://example.test/api");
        service.put("enabled", true);
        MvcResult result = authPost(root, "/api/v1/services", service);
        assertThat(result.getResponse().getStatus())
                .as(result.getResponse().getContentAsString()).isEqualTo(200);
        return body(result).get("data").get("id").asString();
    }

    private void createTool(String root, String name, String serviceId, String path) throws Exception {
        Map<String, Object> tool = new LinkedHashMap<>();
        tool.put("name", name);
        tool.put("description", name);
        tool.put("httpMethod", "POST");
        tool.put("serviceId", serviceId);
        tool.put("originPath", path);
        tool.put("request", Map.of(
                "headers", List.of(), "cookies", List.of(), "queryParams", List.of(),
                "requestBody", Map.of("type", "none", "params", List.of())));
        tool.put("response", Map.of("success", Map.of("type", "json")));
        MvcResult result = authPost(root, "/api/v1/tools", tool);
        assertThat(result.getResponse().getStatus())
                .as(result.getResponse().getContentAsString()).isEqualTo(200);
    }

}
