package com.veronicadavichi.mcprestbridge.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.veronicadavichi.mcprestbridge.auth.ApiKeyAuthenticator;
import com.veronicadavichi.mcprestbridge.common.BizException;
import com.veronicadavichi.mcprestbridge.support.AbstractJwtIntegrationTest;
import jakarta.servlet.http.Cookie;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

class ApiKeyIntegrationTest extends AbstractJwtIntegrationTest {

    @Test
    void createDefaultsNeverExpiresAndListsNeverLeakSecrets() throws Exception {
        String root = rootToken();
        Instant before = Instant.now();
        JsonNode created = createKey(root, Map.of("name", "ci"));
        String token = created.get("token").asString();
        JsonNode key = created.get("apiKey");
        assertThat(token).matches("mcp_[0-9a-z]+_[0-9A-Za-z]+");
        assertThat(token).startsWith("mcp_1_");
        assertThat(key.get("neverExpires").asBoolean()).isFalse();
        assertThat(key.get("scopeMode").asString()).isEqualTo("ALL");
        assertThat(key.get("status").asString()).isEqualTo("ACTIVE");
        assertThat(key.get("serviceIds").size()).isZero();
        assertThat(key.get("userId").asString()).isEqualTo(String.valueOf(rootUserId()));
        assertThat(key.get("userDisplayName").asString()).isEqualTo("root");
        Instant expiresAt = Instant.parse(key.get("expiresAt").asString());
        assertThat(Duration.between(before, expiresAt)).isBetween(Duration.ofDays(89), Duration.ofDays(91));
        String id = key.get("id").asString();
        assertThat(jdbc().queryForObject(
                "SELECT token_hash FROM mcp_client_token WHERE id = ?", String.class, Long.parseLong(id)))
                .hasSize(64).isEqualTo(com.veronicadavichi.mcprestbridge.auth.TokenCodec.sha256Hex(token));
        assertThat(jdbc().queryForObject(
                "SELECT token_prefix FROM mcp_client_token WHERE id = ?", String.class, Long.parseLong(id)))
                .isEqualTo(key.get("tokenPrefix").asString())
                .isEqualTo(token.substring(0, 10));
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_client_token WHERE token_hash = ?", Integer.class, token)).isZero();

        MvcResult list = authGet(root, "/api/v1/access/api-keys");
        assertCode(list, 200, 20000);
        String listText = list.getResponse().getContentAsString();
        assertThat(listText).contains(key.get("tokenPrefix").asString()).doesNotContain(token);
        assertThat(listText).doesNotContain("tokenHash", "token_hash", "password");
        assertThat(body(list).get("data").get("total").asLong()).isEqualTo(1);
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_operation_log WHERE " + detailExpr() + " LIKE ?",
                Integer.class, "%" + token + "%")).isZero();
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_operation_log WHERE action = 'APIKEY_CREATE'"
                        + " AND " + detailExpr() + " LIKE '%neverExpires%false%'", Integer.class)).isEqualTo(1);

        JsonNode permanent = createKey(root, Map.of("name", "permanent", "neverExpires", true));
        assertThat(permanent.get("apiKey").get("neverExpires").asBoolean()).isTrue();
        assertThat(permanent.get("apiKey").get("expiresAt").isNull()).isTrue();
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_client_token WHERE expires_at IS NULL", Integer.class)).isEqualTo(1);
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_operation_log WHERE action = 'APIKEY_CREATE'"
                        + " AND " + detailExpr() + " LIKE '%neverExpires%true%'", Integer.class)).isEqualTo(1);

        assertCode(authPost(root, "/api/v1/access/api-keys", Map.of(
                "name", "both", "neverExpires", true,
                "expiresAt", Instant.now().plusSeconds(3600).toString())), 400, 40001);
        assertCode(authPost(root, "/api/v1/access/api-keys", Map.of(
                "name", "past", "expiresAt", Instant.now().minusSeconds(60).toString())), 400, 40001);
        assertCode(authPost(root, "/api/v1/access/api-keys", Map.of("name", " ")), 400, 40001);
        assertCode(authPost(root, "/api/v1/access/api-keys", Map.of()), 400, 40001);
    }

    @Test
    void ownershipStatusDeleteAndScopeReplacement() throws Exception {
        String root = rootToken();
        JsonNode rootKey = createKey(root, Map.of("name", "root-key"));
        String rootKeyId = rootKey.get("apiKey").get("id").asString();
        String rootKeyToken = rootKey.get("token").asString();

        createUser(root, "alice", "USER", "AlicePass123");
        long aliceId = userId("alice");
        clearMustChange(aliceId, 1L);
        String alice = loginToken("default", "alice", "AlicePass123");
        JsonNode aliceKey = createKey(alice, Map.of("name", "alice-key"));
        String aliceToken = aliceKey.get("token").asString();
        String aliceKeyId = aliceKey.get("apiKey").get("id").asString();

        MvcResult mine = authGet(alice, "/api/v1/access/api-keys");
        assertCode(mine, 200, 20000);
        assertThat(body(mine).get("data").get("total").asLong()).isEqualTo(1);
        assertThat(body(mine).get("data").get("list").get(0).get("name").asString()).isEqualTo("alice-key");
        assertCode(authGet(alice, "/api/v1/access/api-keys?scope=tenant"), 403, 40300);
        assertCode(authGet(alice, "/api/v1/access/api-keys?scope=bad"), 400, 40001);

        // Ownership: alice cannot touch root's key.
        assertCode(authPatch(alice, "/api/v1/access/api-keys/" + rootKeyId + "/status",
                Map.of("status", "DISABLED")), 403, 40300);
        assertCode(authDelete(alice, "/api/v1/access/api-keys/" + rootKeyId), 403, 40300);
        assertCode(authPut(alice, "/api/v1/access/api-keys/" + rootKeyId + "/services",
                Map.of("scopeMode", "ALL")), 403, 40300);

        // Admin scope and management.
        createUser(root, "admin1", "ADMIN", "AdminPass123");
        long adminId = userId("admin1");
        clearMustChange(adminId, 1L);
        String admin = loginToken("default", "admin1", "AdminPass123");
        MvcResult tenantList = authGet(admin, "/api/v1/access/api-keys?scope=tenant");
        assertCode(tenantList, 200, 20000);
        assertThat(body(tenantList).get("data").get("total").asLong()).isEqualTo(2);
        assertCode(authPatch(admin, "/api/v1/access/api-keys/" + rootKeyId + "/status",
                Map.of("status", "DISABLED")), 200, 20000);
        assertThatThrownBy(() -> apiKeyAuthenticator.authenticate(rootKeyToken, "10.0.0.1"))
                .isInstanceOf(BizException.class);
        assertCode(authPatch(admin, "/api/v1/access/api-keys/" + rootKeyId + "/status",
                Map.of("status", "ACTIVE")), 200, 20000);
        assertThat(apiKeyAuthenticator.authenticate(rootKeyToken, "10.0.0.1").tokenId())
                .isEqualTo(Long.parseLong(rootKeyId));
        // Idempotent status change.
        assertCode(authPatch(admin, "/api/v1/access/api-keys/" + rootKeyId + "/status",
                Map.of("status", "ACTIVE")), 200, 20000);

        // Scope replacement rules for alice's key.
        MvcResult s1 = authPost(root, "/api/v1/services", serviceBody("Alpha"));
        assertCode(s1, 200, 20000);
        MvcResult s2 = authPost(root, "/api/v1/services", serviceBody("Beta"));
        assertCode(s2, 200, 20000);
        String service1 = body(s1).get("data").get("id").asString();
        String service2 = body(s2).get("data").get("id").asString();

        assertCode(authPut(alice, "/api/v1/access/api-keys/" + aliceKeyId + "/services",
                Map.of("scopeMode", "ALL", "serviceIds", List.of(service1))), 400, 40001);
        assertCode(authPut(alice, "/api/v1/access/api-keys/" + aliceKeyId + "/services",
                Map.of("scopeMode", "WHITELIST", "serviceIds", List.of("abc"))), 400, 40001);
        assertCode(authPut(alice, "/api/v1/access/api-keys/" + aliceKeyId + "/services",
                Map.of("scopeMode", "WHITELIST", "serviceIds", List.of("999999999"))), 403, 40300);
        assertCode(authPut(alice, "/api/v1/access/api-keys/" + aliceKeyId + "/services",
                Map.of("scopeMode", "BAD")), 400, 40001);

        MvcResult scoped = authPut(alice, "/api/v1/access/api-keys/" + aliceKeyId + "/services",
                Map.of("scopeMode", "WHITELIST", "serviceIds", List.of(service1, service2, service1)));
        assertCode(scoped, 200, 20000);
        assertThat(body(scoped).get("data").get("scopeMode").asString()).isEqualTo("WHITELIST");
        assertThat(body(scoped).get("data").get("serviceIds").size()).isEqualTo(2);
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_token_service_scope WHERE token_id = ?", Integer.class,
                Long.parseLong(aliceKeyId))).isEqualTo(2);
        assertThat(apiKeyAuthenticator.authenticate(aliceToken, "10.0.0.2").scopeMode())
                .isEqualTo("WHITELIST");

        // A service from another tenant is rejected.
        MvcResult otherTenant = authPost(root, "/api/v1/tenants", Map.of(
                "code", "othertenant", "name", "Other Tenant",
                "adminUsername", "otherboss", "adminPassword", "OtherPass123"));
        assertCode(otherTenant, 200, 20000);
        long otherTenantId = Long.parseLong(body(otherTenant).get("data").get("id").asString());
        long otherBossId = userId("otherboss");
        clearMustChange(otherBossId, otherTenantId);
        String otherBoss = loginToken("othertenant", "otherboss", "OtherPass123");
        MvcResult otherService = authPost(otherBoss, "/api/v1/services", serviceBody("Foreign"));
        assertCode(otherService, 200, 20000);
        String foreignService = body(otherService).get("data").get("id").asString();
        assertCode(authPut(alice, "/api/v1/access/api-keys/" + aliceKeyId + "/services",
                Map.of("scopeMode", "WHITELIST", "serviceIds", List.of(foreignService))), 403, 40300);

        // WHITELIST empty is allowed and means "sees nothing"; ALL clears rows.
        MvcResult empty = authPut(alice, "/api/v1/access/api-keys/" + aliceKeyId + "/services",
                Map.of("scopeMode", "WHITELIST"));
        assertCode(empty, 200, 20000);
        assertThat(body(empty).get("data").get("serviceIds").size()).isZero();
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_token_service_scope WHERE token_id = ?", Integer.class,
                Long.parseLong(aliceKeyId))).isZero();
        assertCode(authPut(alice, "/api/v1/access/api-keys/" + aliceKeyId + "/services",
                Map.of("scopeMode", "ALL")), 200, 20000);
        assertThat(jdbc().queryForObject(
                "SELECT scope_mode FROM mcp_client_token WHERE id = ?", String.class,
                Long.parseLong(aliceKeyId))).isEqualTo("ALL");

        // Disable, delete and re-enable behavior.
        assertCode(authPatch(alice, "/api/v1/access/api-keys/" + aliceKeyId + "/status",
                Map.of("status", "DISABLED")), 200, 20000);
        assertThatThrownBy(() -> apiKeyAuthenticator.authenticate(aliceToken, "10.0.0.2"))
                .isInstanceOf(BizException.class);
        assertCode(authPatch(alice, "/api/v1/access/api-keys/" + aliceKeyId + "/status",
                Map.of("status", "ACTIVE")), 200, 20000);
        assertThat(apiKeyAuthenticator.authenticate(aliceToken, "10.0.0.2").tokenId())
                .isEqualTo(Long.parseLong(aliceKeyId));

        assertCode(authDelete(alice, "/api/v1/access/api-keys/" + aliceKeyId), 200, 20000);
        assertThat(jdbc().queryForObject(
                "SELECT deleted_seq FROM mcp_client_token WHERE id = ?", Long.class,
                Long.parseLong(aliceKeyId))).isNotZero();
        assertThatThrownBy(() -> apiKeyAuthenticator.authenticate(aliceToken, "10.0.0.2"))
                .isInstanceOf(BizException.class);
        assertThat(body(authGet(alice, "/api/v1/access/api-keys")).get("data").get("total").asLong()).isZero();

        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_operation_log WHERE action = 'APIKEY_SCOPE'", Integer.class))
                .isGreaterThanOrEqualTo(2);
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_operation_log WHERE action = 'APIKEY_DELETE'", Integer.class))
                .isEqualTo(1);
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_operation_log WHERE " + detailExpr() + " LIKE ?",
                Integer.class, "%" + aliceToken + "%")).isZero();
    }

    @Test
    void apiKeyAuthenticatorChainUsageAndMcpIsolation() throws Exception {
        String root = rootToken();
        MvcResult svc = authPost(root, "/api/v1/services", serviceBody("Chain"));
        String serviceId = body(svc).get("data").get("id").asString();
        createUser(root, "alice", "USER", "AlicePass123");
        long aliceId = userId("alice");
        clearMustChange(aliceId, 1L);
        String alice = loginToken("default", "alice", "AlicePass123");
        JsonNode created = createKey(alice, Map.of("name", "chain-key"));
        String apiKey = created.get("token").asString();
        String keyId = created.get("apiKey").get("id").asString();
        assertCode(authPut(alice, "/api/v1/access/api-keys/" + keyId + "/services",
                Map.of("scopeMode", "WHITELIST", "serviceIds", List.of(serviceId))), 200, 20000);

        var principal = apiKeyAuthenticator.authenticate(apiKey, "10.9.8.7");
        assertThat(principal.source()).isEqualTo("MCP");
        assertThat(principal.userId()).isEqualTo(aliceId);
        assertThat(principal.tenantId()).isEqualTo(1L);
        assertThat(principal.role()).isEqualTo("USER");
        assertThat(principal.tokenId()).isEqualTo(Long.parseLong(keyId));
        assertThat(principal.scopeMode()).isEqualTo("WHITELIST");
        assertThat(principal.tenantCode()).isEqualTo("default");

        boolean usageRecorded = false;
        for (int i = 0; i < 60; i++) {
            String ip = jdbc().queryForObject(
                    "SELECT last_used_ip FROM mcp_client_token WHERE id = ?", String.class, Long.parseLong(keyId));
            if (ip != null) {
                usageRecorded = "10.9.8.7".equals(ip);
                break;
            }
            Thread.sleep(50L);
        }
        assertThat(usageRecorded).as("last_used_at/ip updated asynchronously").isTrue();
        assertThat(jdbc().queryForObject(
                "SELECT last_used_at FROM mcp_client_token WHERE id = ?", Timestamp.class,
                Long.parseLong(keyId))).isNotNull();

        // api-key is not accepted on the management API.
        assertCode(mockMvc.perform(get("/api/v1/auth/me")
                        .header("Authorization", "Bearer " + apiKey)).andReturn(), 401, 40100);

        // MCP endpoints: only api-key is accepted; JWT cookie/Bearer are ignored.
        MvcResult mcpNoAuth = mockMvc.perform(post("/mcp")
                        .contentType(MediaType.APPLICATION_JSON).content("{}")).andReturn();
        assertThat(mcpNoAuth.getResponse().getStatus()).isEqualTo(401);
        assertThat(body(mcpNoAuth).get("error").get("code").asInt()).isEqualTo(-32001);
        MvcResult mcpCookie = mockMvc.perform(post("/mcp")
                        .cookie(new Cookie("mcp_console_jwt", root))
                        .contentType(MediaType.APPLICATION_JSON).content("{}")).andReturn();
        assertThat(mcpCookie.getResponse().getStatus()).isEqualTo(401);
        MvcResult mcpJwt = mockMvc.perform(post("/mcp")
                        .header("Authorization", "Bearer " + root)
                        .contentType(MediaType.APPLICATION_JSON).content("{}")).andReturn();
        assertThat(mcpJwt.getResponse().getStatus()).isEqualTo(401);
        MvcResult mcpCrossOrigin = mockMvc.perform(post("/mcp")
                        .header("Authorization", "Bearer " + apiKey)
                        .header("Origin", "http://evil.test")
                        .contentType(MediaType.APPLICATION_JSON).content("{}")).andReturn();
        assertThat(mcpCrossOrigin.getResponse().getStatus()).isEqualTo(403);
        assertThat(body(mcpCrossOrigin).get("error").get("code").asInt()).isEqualTo(-32003);

        // Expired key, disabled user, and suspended tenant all fail closed.
        jdbc().update("UPDATE mcp_client_token SET expires_at = ? WHERE id = ?",
                Timestamp.from(Instant.now().minusSeconds(60)), Long.parseLong(keyId));
        assertThatThrownBy(() -> apiKeyAuthenticator.authenticate(apiKey, "10.0.0.1"))
                .isInstanceOf(BizException.class);
        jdbc().update("UPDATE mcp_client_token SET expires_at = NULL WHERE id = ?", Long.parseLong(keyId));
        assertThat(apiKeyAuthenticator.authenticate(apiKey, "10.0.0.1").userId()).isEqualTo(aliceId);

        jdbc().update("UPDATE mcp_user SET status = 'DISABLED' WHERE id = ?", aliceId);
        try {
            assertThatThrownBy(() -> apiKeyAuthenticator.authenticate(apiKey, "10.0.0.1"))
                    .isInstanceOf(BizException.class);
        } finally {
            jdbc().update("UPDATE mcp_user SET status = 'ACTIVE' WHERE id = ?", aliceId);
        }
        assertThat(apiKeyAuthenticator.authenticate(apiKey, "10.0.0.1").userId()).isEqualTo(aliceId);

        jdbc().update("UPDATE mcp_tenant SET status = 'SUSPENDED' WHERE id = 1");
        try {
            assertThatThrownBy(() -> apiKeyAuthenticator.authenticate(apiKey, "10.0.0.1"))
                    .isInstanceOf(BizException.class);
        } finally {
            jdbc().update("UPDATE mcp_tenant SET status = 'ACTIVE' WHERE id = 1");
        }
        assertThat(apiKeyAuthenticator.authenticate(apiKey, "10.0.0.1").userId()).isEqualTo(aliceId);
        assertThatThrownBy(() -> apiKeyAuthenticator.authenticate("mcp_1_nope", "10.0.0.1"))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> apiKeyAuthenticator.authenticate("garbage", "10.0.0.1"))
                .isInstanceOf(BizException.class);
    }

    private String rootToken() throws Exception {
        return loginToken("default", ROOT_USERNAME, ROOT_PASSWORD);
    }

    private void createUser(String token, String username, String role, String password) throws Exception {
        MvcResult result = authPost(token, "/api/v1/users", Map.of(
                "username", username, "displayName", username, "role", role, "password", password));
        assertCode(result, 200, 20000);
    }

    private JsonNode createKey(String token, Map<String, Object> payload) throws Exception {
        MvcResult result = authPost(token, "/api/v1/access/api-keys", payload);
        assertCode(result, 200, 20000);
        return body(result).get("data");
    }

    private static Map<String, Object> serviceBody(String name) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("shortName", name.toLowerCase().substring(0, Math.min(3, name.length())));
        body.put("urlPrefix", "http://example.test/api");
        body.put("enabled", true);
        return body;
    }

    private MvcResult authGet(String token, String path) throws Exception {
        return mockMvc.perform(get(path).header("Authorization", "Bearer " + token)).andReturn();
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

    private MvcResult authPatch(String token, String path, Object payload) throws Exception {
        return mockMvc.perform(patch(path)
                .header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(JSON.writeValueAsString(payload))).andReturn();
    }

    private MvcResult authDelete(String token, String path) throws Exception {
        return mockMvc.perform(delete(path).header("Authorization", "Bearer " + token)).andReturn();
    }

    private static void assertCode(MvcResult result, int httpStatus, int code) throws Exception {
        assertThat(result.getResponse().getStatus())
                .as("HTTP status, body=%s", result.getResponse().getContentAsString())
                .isEqualTo(httpStatus);
        assertThat(body(result).get("code").asInt())
                .as("business code, body=%s", result.getResponse().getContentAsString())
                .isEqualTo(code);
    }
}
