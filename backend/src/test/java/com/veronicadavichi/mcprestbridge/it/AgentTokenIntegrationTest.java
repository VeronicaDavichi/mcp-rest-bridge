package com.veronicadavichi.mcprestbridge.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.veronicadavichi.mcprestbridge.auth.AgentAuthService;
import com.veronicadavichi.mcprestbridge.auth.ApiKeyAuthenticator;
import com.veronicadavichi.mcprestbridge.auth.TokenCodec;
import com.veronicadavichi.mcprestbridge.common.BizException;
import com.veronicadavichi.mcprestbridge.support.AbstractJwtIntegrationTest;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

/**
 * 011 agent tokens (011 G1~G6 / REQ-N2): admin-only REST, one-time agt_
 * plaintext, 90-day default, no permanent, immediate disable/delete,
 * token_type isolation from data-plane api-keys.
 */
class AgentTokenIntegrationTest extends AbstractJwtIntegrationTest {

    @Autowired
    private AgentAuthService agentAuthService;
    @Autowired
    private ApiKeyAuthenticator apiKeyAuthenticator;

    @Test
    void agentTokenLifecyclePermissionsAndCrossCredentialIsolation() throws Exception {
        String root = rootToken();
        String alice = createUser(root, "alice", "USER", "AlicePass123");
        String bob = createUser(root, "bob", "ADMIN", "BobPass123");
        long bobId = userId("bob");

        assertCode(authGet(alice, "/api/v1/access/agent-tokens"), 403, 40300);
        assertCode(authPost(alice, "/api/v1/access/agent-tokens", Map.of("name", "Nope")), 403, 40300);

        // Defaults: now+90 days, ACTIVE, token_type=AGENT, hash/prefix only.
        Instant before = Instant.now();
        MvcResult created = authPost(bob, "/api/v1/access/agent-tokens", Map.of(
                "name", "Agent One", "description", "for coding agent"));
        assertCode(created, 200, 20000);
        JsonNode data = body(created).get("data");
        String token = data.get("token").asString();
        JsonNode view = data.get("agentToken");
        long agentId = Long.parseLong(view.get("id").asString());
        assertThat(token).startsWith("agt_").startsWith(view.get("tokenPrefix").asString());
        assertThat(TokenCodec.isAgentToken(token)).isTrue();
        assertThat(TokenCodec.tenantIdOf(token)).isEqualTo(1L);
        assertThat(view.get("name").asString()).isEqualTo("Agent One");
        assertThat(view.get("status").asString()).isEqualTo("ACTIVE");
        assertThat(Long.parseLong(view.get("ownerUserId").asString())).isEqualTo(bobId);
        assertThat(view.get("ownerDisplayName").asString()).isEqualTo("bob");
        Instant expiresAt = Instant.parse(view.get("expiresAt").asString());
        assertThat(expiresAt).isAfter(before.plus(Duration.ofDays(89)))
                .isBefore(before.plus(Duration.ofDays(91)));
        assertThat(jdbc().queryForObject(
                "SELECT token_type FROM mcp_client_token WHERE id = ?", String.class, agentId))
                .isEqualTo("AGENT");
        assertThat(jdbc().queryForObject(
                "SELECT scope_mode FROM mcp_client_token WHERE id = ?", String.class, agentId))
                .isEqualTo("ALL");
        assertThat(jdbc().queryForObject(
                "SELECT token_hash FROM mcp_client_token WHERE id = ?", String.class, agentId))
                .isEqualTo(TokenCodec.sha256Hex(token)).isNotEqualTo(token);
        assertThat(jdbc().queryForObject(
                "SELECT token_prefix FROM mcp_client_token WHERE id = ?", String.class, agentId))
                .isEqualTo(view.get("tokenPrefix").asString());
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_client_token WHERE token_hash = ?", Integer.class, token)).isZero();
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_operation_log WHERE action = 'AGENT_TOKEN_CREATE'"
                        + " AND user_name = 'bob' AND target_id = ?", Integer.class, agentId)).isEqualTo(1);

        // Validation: past expiry, no permanent, blank name.
        assertCode(authPost(bob, "/api/v1/access/agent-tokens", Map.of(
                "name", "Past", "expiresAt", Instant.now().minusSeconds(60).toString())), 400, 40001);
        assertCode(authPost(bob, "/api/v1/access/agent-tokens", Map.of(
                "name", "Forever", "neverExpires", true)), 400, 40001);
        assertCode(authPost(bob, "/api/v1/access/agent-tokens", Map.of("name", "  ")), 400, 40001);
        assertCode(authPost(bob, "/api/v1/access/agent-tokens", Map.of(
                "name", "x".repeat(101))), 400, 40001);
        MvcResult explicit = authPost(bob, "/api/v1/access/agent-tokens", Map.of(
                "name", "Short Lived", "expiresAt", Instant.now().plusSeconds(7200).toString()));
        assertCode(explicit, 200, 20000);
        Instant explicitExpiry = Instant.parse(
                body(explicit).get("data").get("agentToken").get("expiresAt").asString());
        assertThat(explicitExpiry).isBefore(Instant.now().plus(Duration.ofHours(3)));

        // Agent tokens are NOT api-keys and vice versa.
        MvcResult apiKey = authPost(bob, "/api/v1/access/api-keys", Map.of("name", "API One"));
        assertCode(apiKey, 200, 20000);
        long apiKeyId = Long.parseLong(body(apiKey).get("data").get("apiKey").get("id").asString());
        String apiKeyToken = body(apiKey).get("data").get("token").asString();
        JsonNode agentPage = body(authGet(bob, "/api/v1/access/agent-tokens")).get("data");
        assertThat(agentPage.get("total").asLong()).isEqualTo(2);
        List<String> agentIds = new java.util.ArrayList<>();
        for (JsonNode item : agentPage.get("list")) {
            agentIds.add(item.get("id").asString());
        }
        assertThat(agentIds).doesNotContain(String.valueOf(apiKeyId)).contains(String.valueOf(agentId));
        JsonNode apiPage = body(authGet(bob, "/api/v1/access/api-keys")).get("data");
        List<String> apiIds = new java.util.ArrayList<>();
        for (JsonNode item : apiPage.get("list")) {
            apiIds.add(item.get("id").asString());
        }
        assertThat(apiIds).contains(String.valueOf(apiKeyId)).doesNotContain(String.valueOf(agentId));
        assertCode(authPatch(bob, "/api/v1/access/api-keys/" + agentId + "/status", Map.of("status", "DISABLED")),
                404, 40401);
        assertCode(authPatch(bob, "/api/v1/access/agent-tokens/" + apiKeyId + "/status",
                Map.of("status", "DISABLED")), 404, 40401);

        // Credential isolation: agt_ cannot authenticate the data plane; mcp_ cannot authenticate admin MCP.
        MvcResult dataPlane = mockMvc.perform(post("/mcp")
                        .header("Authorization", "Bearer " + token)
                        .header("Accept", "application/json, text/event-stream")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}"))
                .andReturn();
        assertThat(dataPlane.getResponse().getStatus()).isEqualTo(401);
        assertThat(JSON.readTree(dataPlane.getResponse().getContentAsString()).get("error").get("code").asInt())
                .isEqualTo(-32001);
        assertThatThrownBy(() -> agentAuthService.authenticate(apiKeyToken, null))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> apiKeyAuthenticator.authenticate(token, null))
                .isInstanceOf(BizException.class);

        // Agent auth succeeds and records last_used asynchronously.
        var principal = agentAuthService.authenticate(token, "10.1.2.3");
        assertThat(principal.userId()).isEqualTo(bobId);
        assertThat(principal.role()).isEqualTo("ADMIN");
        assertThat(principal.source()).isEqualTo("AGENT");
        assertThat(principal.tokenId()).isEqualTo(agentId);
        long deadline = System.currentTimeMillis() + 3000L;
        String lastIp = null;
        while (System.currentTimeMillis() < deadline) {
            lastIp = jdbc().queryForObject(
                    "SELECT last_used_ip FROM mcp_client_token WHERE id = ?", String.class, agentId);
            if (lastIp != null) {
                break;
            }
            Thread.sleep(50L);
        }
        assertThat(lastIp).isEqualTo("10.1.2.3");

        // Disable -> immediate 40100; enable -> works again; delete -> immediate 40100.
        assertCode(authPatch(bob, "/api/v1/access/agent-tokens/" + agentId + "/status",
                Map.of("status", "DISABLED")), 200, 20000);
        assertThatThrownBy(() -> agentAuthService.authenticate(token, null)).isInstanceOf(BizException.class);
        assertCode(authPatch(bob, "/api/v1/access/agent-tokens/" + agentId + "/status",
                Map.of("status", "ACTIVE")), 200, 20000);
        assertThat(agentAuthService.authenticate(token, null).tokenId()).isEqualTo(agentId);
        assertCode(authPatch(bob, "/api/v1/access/agent-tokens/" + agentId + "/status",
                Map.of("status", "ACTIVE")), 200, 20000);
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_operation_log WHERE action = 'AGENT_TOKEN_STATUS' AND target_id = ?",
                Integer.class, agentId)).isEqualTo(2);

        assertCode(authDelete(bob, "/api/v1/access/agent-tokens/" + agentId), 200, 20000);
        assertThatThrownBy(() -> agentAuthService.authenticate(token, null)).isInstanceOf(BizException.class);
        assertCode(authDelete(bob, "/api/v1/access/agent-tokens/" + agentId), 404, 40401);
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_operation_log WHERE action = 'AGENT_TOKEN_DELETE' AND target_id = ?",
                Integer.class, agentId)).isEqualTo(1);
        assertThat(body(authGet(bob, "/api/v1/access/agent-tokens")).get("data").get("total").asLong())
                .isEqualTo(1);
        assertCode(authGet(alice, "/api/v1/access/agent-tokens"), 403, 40300);
    }

    private String createUser(String root, String username, String role, String password) throws Exception {
        MvcResult created = authPost(root, "/api/v1/users", Map.of(
                "username", username, "displayName", username, "role", role, "password", password));
        assertCode(created, 200, 20000);
        long id = Long.parseLong(body(created).get("data").get("id").asString());
        clearMustChange(id, 1L);
        return loginToken("default", username, password);
    }

    private String rootToken() throws Exception {
        return loginToken("default", ROOT_USERNAME, ROOT_PASSWORD);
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
