package com.veronicadavichi.mcprestbridge.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

import com.veronicadavichi.mcprestbridge.artifacts.security.SsrfTestSupport;
import com.veronicadavichi.mcprestbridge.config.JacksonConfig;
import com.veronicadavichi.mcprestbridge.infra.service.AuditBatchWriter;
import com.veronicadavichi.mcprestbridge.mcp.admin.AdminMcpUrlGuard;
import com.veronicadavichi.mcprestbridge.support.AbstractJwtIntegrationTest;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 011 T-AD5~T-AD10 in the JWT/agent-token context: protocol + auth isolation,
 * service/tool tools and hard rules, batch/version rules, real tool.test with
 * SSRF + 5s timeout, agent audit and Redis rate limits.
 */
class AdminMcpIntegrationTest extends AbstractJwtIntegrationTest {

    private static final JsonMapper JSON = JacksonConfig.mapperForTests();
    private static final String ACCEPT = "application/json, text/event-stream";
    private static final String VERSION = "2026-07-28";
    private static final int UPSTREAM_PORT = freePort();
    private static final long UNKNOWN_ID = 987654321012345L;
    private static final List<String> TOOL_NAMES = List.of(
            "service.list", "service.get", "service.upsert", "service.delete",
            "tool.list", "tool.upsert", "tool.batchUpsert", "tool.delete",
            "tool.test", "schema.describe");
    private static final HttpServer UPSTREAM = startUpstream();

    @Autowired
    private StringRedisTemplate redis;
    @Autowired
    private Clock clock;
    @Autowired
    private AuditBatchWriter auditBatchWriter;

    @AfterAll
    static void stopUpstream() {
        UPSTREAM.stop(0);
    }

    @BeforeEach
    void useLoopbackPolicy() {
        AdminMcpUrlGuard.useTestGuard(SsrfTestSupport.loopback(UPSTREAM_PORT));
    }

    @AfterEach
    void clearLoopbackPolicy() {
        AdminMcpUrlGuard.clearTestGuard();
    }

    // ---- A. credentials + protocol -------------------------------------------

    @Test
    void agentCredentialIsolationProtocolContractAndAudit() throws Exception {
        String root = rootToken();
        String admin = createUser(root, "admin1", "ADMIN", "AdminPass123");
        AgentToken agent = createAgent(admin, "coding agent");
        MvcResult apiKeyResult = authPost(admin, "/api/v1/access/api-keys", Map.of("name", "data key"));
        assertCode(apiKeyResult, 200, 20000);
        String apiKey = body(apiKeyResult).get("data").get("token").asString();

        // No credential / api-key / console JWT -> HTTP 401 + JSON-RPC -32001.
        MvcResult noAuth = adminCall(rpcRequest("server/discover", null, null), "server/discover", null, null);
        assertRpcError(noAuth, 401, -32001);
        MvcResult withApiKey = adminCall(rpcRequest("server/discover", null, null), "server/discover", null, apiKey);
        assertRpcError(withApiKey, 401, -32001);
        MvcResult withJwt = adminCall(rpcRequest("server/discover", null, null), "server/discover", null, admin);
        assertRpcError(withJwt, 401, -32001);

        // Agent token is rejected by the data-plane endpoint.
        MvcResult agtOnData = mockMvc.perform(post("/mcp").contentType(MediaType.APPLICATION_JSON)
                .header("Accept", ACCEPT).header("Authorization", "Bearer " + agent.token())
                .content("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}")).andReturn();
        assertThat(agtOnData.getResponse().getStatus()).isEqualTo(401);
        assertThat(body(agtOnData).get("error").get("code").asInt()).isEqualTo(-32001);

        // Configured agent token works; clientInfo is captured in the audit row.
        MvcResult discover = adminCall(rpcRequest("server/discover", null,
                Map.of("name", "codex", "version", "9.9")), "server/discover", null, agent.token());
        assertThat(discover.getResponse().getStatus()).isEqualTo(200);
        JsonNode result = body(discover).get("result");
        assertThat(result.get("supportedVersions").get(0).asString()).isEqualTo(VERSION);
        assertThat(result.get("capabilities").get("tools").isEmpty()).isTrue();
        assertThat(result.get("resultType").asString()).isEqualTo("complete");
        assertThat(result.has("serverInfo")).isFalse();
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_agent_audit WHERE token_id = ? AND tool_name = 'server/discover'"
                        + " AND action = 'READ' AND result = 'OK' AND LENGTH(request_digest) = 64", Integer.class,
                agent.id())).isEqualTo(1);
        assertThat(jdbc().queryForObject(
                "SELECT client_info FROM mcp_agent_audit WHERE tool_name = 'server/discover'", String.class))
                .isEqualTo("codex/9.9");

        MvcResult list = adminCall(rpcRequest("tools/list", null, null), "tools/list", null, agent.token());
        assertThat(list.getResponse().getStatus()).isEqualTo(200);
        JsonNode tools = body(list).get("result").get("tools");
        assertThat(tools.size()).isEqualTo(10);
        for (int i = 0; i < tools.size(); i++) {
            assertThat(tools.get(i).get("name").asString()).isEqualTo(TOOL_NAMES.get(i));
            assertThat(tools.get(i).get("inputSchema").get("type").asString()).isEqualTo("object");
        }

        // tools/call schema.describe (a tool, not a top-level method).
        MvcResult schema = toolCall(agent.token(), "schema.describe", Map.of());
        assertThat(isError(schema)).isFalse();
        JsonNode schemaData = toolJson(schema);
        assertThat(schemaData.get("tools").size()).isEqualTo(10);
        assertThat(schemaData.get("notes").get("rateLimit").asString()).contains("60/min");
        assertThat(jdbc().queryForObject(
                "SELECT request_digest FROM mcp_agent_audit WHERE tool_name = 'schema.describe' AND result = 'OK'",
                String.class)).isEqualTo(sha256Hex("{}"));

        // request_digest is SHA-256 over canonical (key-sorted) arguments JSON.
        LinkedHashMap<String, Object> digestArgs = new LinkedHashMap<>();
        digestArgs.put("page", 2);
        digestArgs.put("keyword", "digest");
        assertThat(isError(toolCall(agent.token(), "service.list", digestArgs))).isFalse();
        assertThat(jdbc().queryForObject(
                "SELECT request_digest FROM mcp_agent_audit WHERE tool_name = 'service.list'", String.class))
                .isEqualTo(sha256Hex("{\"keyword\":\"digest\",\"page\":2}"));

        // Non-POST verbs are 405 even without credentials.
        for (HttpMethod method : List.of(HttpMethod.GET, HttpMethod.DELETE, HttpMethod.OPTIONS)) {
            MvcResult other = mockMvc.perform(request(method, "/admin/mcp")).andReturn();
            assertThat(other.getResponse().getStatus()).as(method.name()).isEqualTo(405);
            assertThat(other.getResponse().getHeader("Allow")).contains("POST");
        }
    }

    // ---- B. service tools -----------------------------------------------------

    @Test
    void serviceToolsAreDraftOnlyPreserveCredentialsAndUseCascadeDeleteRules() throws Exception {
        String root = rootToken();
        String admin = createUser(root, "admin1", "ADMIN", "AdminPass123");
        AgentToken agent = createAgent(admin, "svc agent");
        String base = upstreamBase();
        long serviceId = consoleService(admin, "Preserve Svc", "pres", base, true,
                List.of(fixedHeaderAuth("X-Fixed", "fixedHeader", "svc-secret")));

        // list / get never expose authParams or their values.
        String listText = textOf(toolCall(agent.token(), "service.list", Map.of("keyword", "preserve")));
        assertThat(listText).doesNotContain("svc-secret").doesNotContain("authParams");
        JsonNode list = JSON.readTree(listText);
        assertThat(list.get("total").asLong()).isEqualTo(1);
        JsonNode listed = list.get("services").get(0);
        assertThat(Long.parseLong(listed.get("id").asString())).isEqualTo(serviceId);
        assertThat(listed.get("enabled").asBoolean()).isTrue();
        assertThat(listed.get("toolCount").asInt()).isZero();
        assertThat(listed.has("authParams")).isFalse();
        String getText = textOf(toolCall(agent.token(), "service.get", Map.of("serviceId", serviceId)));
        assertThat(getText).doesNotContain("svc-secret").doesNotContain("authParams");
        JsonNode detail = JSON.readTree(getText);
        assertThat(detail.get("service").get("name").asString()).isEqualTo("Preserve Svc");
        assertThat(detail.get("tools").size()).isZero();

        // Upsert by name updates mutable fields while preserving enabled + authParams.
        JsonNode updated = toolJson(toolCall(agent.token(), "service.upsert",
                serviceInput("Preserve Svc", "pres2", base, "updated by agent", 0)));
        assertThat(updated.get("created").asBoolean()).isFalse();
        assertThat(updated.get("enabled").asBoolean()).isTrue();
        assertThat(updated.get("version").asInt()).isEqualTo(1);
        assertThat(jdbc().queryForObject("SELECT short_name FROM mcp_service WHERE id = ?", String.class,
                serviceId)).isEqualTo("pres2");
        assertThat(jdbc().queryForObject("SELECT enabled FROM mcp_service WHERE id = ?", Boolean.class,
                serviceId)).isTrue();
        assertThat(jdbc().queryForObject(
                "SELECT value FROM mcp_service_auth_param WHERE service_id = ? AND deleted_seq = 0",
                String.class, serviceId)).isEqualTo("svc-secret");
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_service_auth_param WHERE service_id = ? AND deleted_seq = 0",
                Integer.class, serviceId)).isEqualTo(1);

        // expectedVersion mismatch -> 40901 with current; no write happens.
        JsonNode stale = assertBusinessError(toolCall(agent.token(), "service.upsert",
                serviceInput("Preserve Svc", "pres3", base, "stale", 0)), 40901);
        assertThat(stale.get("data").get("current").get("version").asInt()).isEqualTo(1);
        assertThat(jdbc().queryForObject("SELECT short_name FROM mcp_service WHERE id = ?", String.class,
                serviceId)).isEqualTo("pres2");

        // New services are drafts; created_by is the agent token owner.
        JsonNode created = toolJson(toolCall(agent.token(), "service.upsert",
                serviceInput("Agent Svc", "agent", base, "agent created", null)));
        long agentSvcId = Long.parseLong(created.get("id").asString());
        assertThat(created.get("created").asBoolean()).isTrue();
        assertThat(created.get("enabled").asBoolean()).isFalse();
        assertThat(created.get("version").asInt()).isZero();
        assertThat(jdbc().queryForObject("SELECT enabled FROM mcp_service WHERE id = ?", Boolean.class,
                agentSvcId)).isFalse();
        assertThat(jdbc().queryForObject("SELECT created_by FROM mcp_service WHERE id = ?", Long.class,
                agentSvcId)).isEqualTo(userId("admin1"));

        // authParams is forbidden (40003); enabled is rejected explicitly (40001).
        JsonNode authForbidden = assertBusinessError(toolCall(agent.token(), "service.upsert",
                serviceInputWithAuth("Auth Attempt", "authatt", base,
                        List.of(fixedHeaderAuth("X-A", "authA", "new-secret")))), 40003);
        assertThat(authForbidden.get("message").asString()).contains("authParams");
        assertThat(jdbc().queryForObject("SELECT COUNT(*) FROM mcp_service WHERE name = 'Auth Attempt'",
                Integer.class)).isZero();
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_service_auth_param WHERE service_id = ? AND deleted_seq = 0",
                Integer.class, serviceId)).isEqualTo(1);
        LinkedHashMap<String, Object> withEnabled = new LinkedHashMap<>(
                serviceInput("Enabled Attempt", "enabled", base, "x", null));
        withEnabled.put("enabled", true);
        JsonNode enabledRejected = assertBusinessError(toolCall(agent.token(), "service.upsert", withEnabled), 40001);
        assertThat(enabledRejected.get("message").asString()).contains("enabled 不可由 agent 修改");

        // SSRF policy: disallowed port / scheme -> 40001; nothing is written.
        assertBusinessError(toolCall(agent.token(), "service.upsert",
                serviceInput("Bad Port", "badport", "http://127.0.0.1:9/api", "x", null)), 40001);
        assertBusinessError(toolCall(agent.token(), "service.upsert",
                serviceInput("Bad Scheme", "badscheme", "ftp://127.0.0.1:" + UPSTREAM_PORT + "/api", "x", null)),
                40001);
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_service WHERE name IN ('Bad Port', 'Bad Scheme')", Integer.class)).isZero();

        // Deletion requires every tool under the service to be disabled.
        JsonNode guardTool = toolJson(toolCall(agent.token(), "tool.upsert", helloPayload("guard", serviceId)));
        long guardId = Long.parseLong(guardTool.get("id").asString());
        assertThat(authPatch(admin, "/api/v1/tools/" + guardId + "/status", Map.of("enabled", true))
                .getResponse().getStatus()).isEqualTo(200);
        JsonNode oneTool = toolJson(toolCall(agent.token(), "service.list", Map.of("keyword", "preserve")));
        assertThat(oneTool.get("services").get(0).get("toolCount").asInt()).isEqualTo(1);
        JsonNode blockedDelete = assertBusinessError(
                toolCall(agent.token(), "service.delete", Map.of("serviceId", serviceId)), 40003);
        assertThat(blockedDelete.get("message").asString()).contains("请先在控制台下架");
        assertThat(jdbc().queryForObject("SELECT COUNT(*) FROM mcp_service WHERE id = ? AND deleted_seq = 0",
                Integer.class, serviceId)).isEqualTo(1);

        // expectedVersion mismatch prevents deletion even when drafts only.
        assertBusinessError(toolCall(agent.token(), "service.delete",
                Map.of("serviceId", serviceId, "expectedVersion", 0)), 40901);
        assertThat(authPatch(admin, "/api/v1/tools/" + guardId + "/status", Map.of("enabled", false))
                .getResponse().getStatus()).isEqualTo(200);
        JsonNode deleted = toolJson(toolCall(agent.token(), "service.delete",
                Map.of("serviceId", serviceId, "expectedVersion", 1)));
        assertThat(deleted.get("deleted").asBoolean()).isTrue();
        assertThat(Long.parseLong(deleted.get("serviceId").asString())).isEqualTo(serviceId);
        assertThat(jdbc().queryForObject("SELECT deleted_seq FROM mcp_service WHERE id = ?", Long.class,
                serviceId)).isPositive();
        assertThat(jdbc().queryForObject("SELECT deleted_seq FROM mcp_tool WHERE id = ?", Long.class,
                guardId)).isPositive();
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_service_auth_param WHERE service_id = ? AND deleted_seq = 0",
                Integer.class, serviceId)).isZero();
        JsonNode again = toolJson(toolCall(agent.token(), "service.delete", Map.of("serviceId", serviceId)));
        assertThat(again.get("deleted").asBoolean()).isFalse();
        assertBusinessError(toolCall(agent.token(), "service.get", Map.of("serviceId", serviceId)), 40401);

        // Soft-deleted names can be rebuilt as a fresh draft.
        JsonNode recreated = toolJson(toolCall(agent.token(), "service.upsert",
                serviceInput("Preserve Svc", "pres", base, "recreated", null)));
        assertThat(recreated.get("created").asBoolean()).isTrue();
        assertThat(recreated.get("enabled").asBoolean()).isFalse();
        assertThat(Long.parseLong(recreated.get("id").asString())).isNotEqualTo(serviceId);

        // Audit: action/target/result matrix; digests are 64 chars and carry no plaintext.
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_agent_audit WHERE tool_name = 'service.upsert' AND action = 'CREATE'"
                        + " AND result = 'OK' AND target_type = 'SERVICE' AND target_id = ?",
                Integer.class, agentSvcId)).isEqualTo(1);
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_agent_audit WHERE tool_name = 'service.upsert' AND action = 'UPDATE'"
                        + " AND result = 'OK' AND target_id = ?", Integer.class, serviceId)).isEqualTo(1);
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_agent_audit WHERE tool_name = 'service.upsert' AND result = 'REJECTED'"
                        + " AND error_code = 40003", Integer.class)).isEqualTo(1);
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_agent_audit WHERE tool_name = 'service.delete' AND action = 'DELETE'"
                        + " AND result = 'OK' AND target_id = ?", Integer.class, serviceId)).isEqualTo(2);
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_agent_audit WHERE tool_name = 'service.delete' AND result = 'REJECTED'"
                        + " AND error_code = 40003", Integer.class)).isEqualTo(1);
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_agent_audit WHERE LENGTH(request_digest) <> 64", Integer.class)).isZero();
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_agent_audit WHERE request_digest LIKE '%secret%'"
                        + " OR client_info LIKE '%secret%' OR tool_name LIKE '%secret%'", Integer.class)).isZero();
    }

    // ---- C. tool tools --------------------------------------------------------

    @Test
    void toolToolsEnforceDraftPinningNamingFixedValuesBatchAndVersions() throws Exception {
        String root = rootToken();
        String admin = createUser(root, "admin1", "ADMIN", "AdminPass123");
        AgentToken agent = createAgent(admin, "tool agent");
        String base = upstreamBase();
        long serviceId = Long.parseLong(toolJson(toolCall(agent.token(), "service.upsert",
                serviceInput("Tool Svc", "tools", base, "tool svc", null))).get("id").asString());
        long otherServiceId = Long.parseLong(toolJson(toolCall(agent.token(), "service.upsert",
                serviceInput("Other Svc", "other", base, "other svc", null))).get("id").asString());

        // Fixed values (non-empty value anywhere in request params) -> 40003.
        Map<String, Object> fixedPayload = toolPayload("fixed.bad", serviceId, "/hello",
                List.of(param("name", "name", "string", null, true, "name to greet")),
                List.of(param("X-Fixed", "fixedHeader", "string", "agent-supplied", false, "fixed credential")));
        JsonNode fixedError = assertBusinessError(toolCall(agent.token(), "tool.upsert", fixedPayload), 40003);
        assertThat(fixedError.get("message").asString()).contains("固定值");
        assertThat(jdbc().queryForObject("SELECT COUNT(*) FROM mcp_tool WHERE name = 'fixed.bad'",
                Integer.class)).isZero();

        // Create: a new tool is enabled=false, version 0.
        JsonNode hello = toolJson(toolCall(agent.token(), "tool.upsert", helloPayload("hello", serviceId)));
        long helloId = Long.parseLong(hello.get("id").asString());
        assertThat(hello.get("created").asBoolean()).isTrue();
        assertThat(hello.get("enabled").asBoolean()).isFalse();
        assertThat(hello.get("version").asInt()).isZero();
        assertThat(Long.parseLong(hello.get("serviceId").asString())).isEqualTo(serviceId);
        JsonNode toolList = toolJson(toolCall(agent.token(), "tool.list", Map.of("serviceId", serviceId)));
        assertThat(toolList.get("total").asLong()).isEqualTo(1);
        JsonNode listedTool = toolList.get("tools").get(0);
        assertThat(Long.parseLong(listedTool.get("id").asString())).isEqualTo(helloId);
        assertThat(listedTool.get("httpMethod").asString()).isEqualTo("GET");
        assertThat(listedTool.get("originPath").asString()).isEqualTo("/hello");
        assertThat(listedTool.get("enabled").asBoolean()).isFalse();
        JsonNode serviceDetail = toolJson(toolCall(agent.token(), "service.get", Map.of("serviceId", serviceId)));
        assertThat(serviceDetail.get("tools").size()).isEqualTo(1);
        assertThat(serviceDetail.get("tools").get(0).get("name").asString()).isEqualTo("hello");
        assertThat(serviceDetail.get("service").get("toolCount").asInt()).isEqualTo(1);

        // enabled is rejected regardless of value.
        LinkedHashMap<String, Object> withEnabled = new LinkedHashMap<>(helloPayload("enabled.tool", serviceId));
        withEnabled.put("enabled", true);
        JsonNode enabledError = assertBusinessError(toolCall(agent.token(), "tool.upsert", withEnabled), 40001);
        assertThat(enabledError.get("message").asString()).contains("enabled 不可由 agent 修改");

        // expectedVersion: success, then stale -> 40901 with current.
        LinkedHashMap<String, Object> update = new LinkedHashMap<>(helloPayload("hello", serviceId));
        update.put("description", "hello v1");
        update.put("expectedVersion", 0);
        JsonNode updated = toolJson(toolCall(agent.token(), "tool.upsert", update));
        assertThat(updated.get("created").asBoolean()).isFalse();
        assertThat(updated.get("enabled").asBoolean()).isFalse();
        assertThat(updated.get("version").asInt()).isEqualTo(1);
        JsonNode stale = assertBusinessError(toolCall(agent.token(), "tool.upsert", update), 40901);
        assertThat(stale.get("data").get("current").get("version").asInt()).isEqualTo(1);

        // Enabling from the console pins enabled=true; agent updates preserve it.
        assertThat(authPatch(admin, "/api/v1/tools/" + helloId + "/status", Map.of("enabled", true))
                .getResponse().getStatus()).isEqualTo(200);
        LinkedHashMap<String, Object> updateV2 = new LinkedHashMap<>(helloPayload("hello", serviceId));
        updateV2.put("description", "hello v2");
        JsonNode updatedV2 = toolJson(toolCall(agent.token(), "tool.upsert", updateV2));
        assertThat(updatedV2.get("created").asBoolean()).isFalse();
        assertThat(updatedV2.get("enabled").asBoolean()).isTrue();
        assertThat(updatedV2.get("version").asInt()).isGreaterThanOrEqualTo(2);
        assertThat(jdbc().queryForObject("SELECT description FROM mcp_tool WHERE id = ?", String.class,
                helloId)).isEqualTo("hello v2");

        // Enabled tools cannot be deleted; drafts can, idempotently.
        JsonNode deleteBlocked = assertBusinessError(
                toolCall(agent.token(), "tool.delete", Map.of("toolId", helloId)), 40003);
        assertThat(deleteBlocked.get("message").asString()).contains("请先在控制台下架");
        assertThat(jdbc().queryForObject("SELECT deleted_seq FROM mcp_tool WHERE id = ?", Long.class,
                helloId)).isZero();
        assertThat(authPatch(admin, "/api/v1/tools/" + helloId + "/status", Map.of("enabled", false))
                .getResponse().getStatus()).isEqualTo(200);
        assertBusinessError(toolCall(agent.token(), "tool.delete",
                Map.of("toolId", helloId, "expectedVersion", 0)), 40901);
        JsonNode deleted = toolJson(toolCall(agent.token(), "tool.delete", Map.of("toolId", helloId)));
        assertThat(deleted.get("deleted").asBoolean()).isTrue();
        assertThat(Long.parseLong(deleted.get("toolId").asString())).isEqualTo(helloId);
        assertThat(jdbc().queryForObject("SELECT deleted_seq FROM mcp_tool WHERE id = ?", Long.class,
                helloId)).isPositive();
        JsonNode deletedAgain = toolJson(toolCall(agent.token(), "tool.delete", Map.of("toolId", helloId)));
        assertThat(deletedAgain.get("deleted").asBoolean()).isFalse();

        // Name conflicts never silently re-attach the tool to another service.
        JsonNode shared = toolJson(toolCall(agent.token(), "tool.upsert", helloPayload("shared", serviceId)));
        assertThat(shared.get("created").asBoolean()).isTrue();
        JsonNode conflict = assertBusinessError(toolCall(agent.token(), "tool.upsert",
                helloPayload("shared", otherServiceId)), 40002);
        assertThat(conflict.get("message").asString()).contains("已被服务").contains("Tool Svc");
        assertThat(jdbc().queryForObject("SELECT service_id FROM mcp_tool WHERE name = 'shared'", Long.class))
                .isEqualTo(serviceId);

        // batchUpsert: independent per-item transactions; failed[] -> isError.
        Map<String, Object> badBatchItem = toolPayload("batch.bad", null, "/hello",
                List.of(param("name", "name", "string", null, true, "name to greet")),
                List.of(param("X-Fixed", "fixedHeader", "string", "agent-supplied", false, "fixed credential")));
        Map<String, Object> batchBody = new LinkedHashMap<>();
        batchBody.put("serviceId", serviceId);
        batchBody.put("tools", List.of(helloPayload("batch.one", serviceId),
                helloPayload("batch.two", serviceId), badBatchItem));
        MvcResult batchResult = toolCall(agent.token(), "tool.batchUpsert", batchBody);
        assertThat(isError(batchResult)).isTrue();
        JsonNode batch = toolJson(batchResult);
        assertThat(batch.get("created").asInt()).isEqualTo(2);
        assertThat(batch.get("updated").asInt()).isZero();
        assertThat(batch.get("failed").size()).isEqualTo(1);
        assertThat(batch.get("failed").get(0).get("index").asInt()).isEqualTo(2);
        assertThat(batch.get("failed").get(0).get("name").asString()).isEqualTo("batch.bad");
        assertThat(batch.get("failed").get(0).get("code").asInt()).isEqualTo(40003);
        assertThat(jdbc().queryForObject("SELECT COUNT(*) FROM mcp_tool WHERE name IN ('batch.one', 'batch.two')"
                + " AND enabled = FALSE AND deleted_seq = 0", Integer.class)).isEqualTo(2);
        assertThat(jdbc().queryForObject("SELECT COUNT(*) FROM mcp_tool WHERE name = 'batch.bad'",
                Integer.class)).isZero();

        // Updating an existing item and creating a new one in one batch.
        LinkedHashMap<String, Object> batchOneV2 = new LinkedHashMap<>(helloPayload("batch.one", null));
        batchOneV2.put("description", "batch one v2");
        Map<String, Object> secondBatch = new LinkedHashMap<>();
        secondBatch.put("serviceId", serviceId);
        secondBatch.put("tools", List.of(batchOneV2, helloPayload("batch.three", null)));
        MvcResult secondResult = toolCall(agent.token(), "tool.batchUpsert", secondBatch);
        assertThat(isError(secondResult)).isFalse();
        JsonNode second = toolJson(secondResult);
        assertThat(second.get("created").asInt()).isEqualTo(1);
        assertThat(second.get("updated").asInt()).isEqualTo(1);
        assertThat(second.get("failed").size()).isZero();
        assertThat(jdbc().queryForObject("SELECT description FROM mcp_tool WHERE name = 'batch.one'",
                String.class)).isEqualTo("batch one v2");
        assertThat(jdbc().queryForObject("SELECT enabled FROM mcp_tool WHERE name = 'batch.three'",
                Boolean.class)).isFalse();

        // >50 items and mismatched item serviceId are rejected as batch errors.
        List<Map<String, Object>> many = new ArrayList<>();
        for (int i = 0; i < 51; i++) {
            many.add(helloPayload("many." + i, null));
        }
        Map<String, Object> tooMany = new LinkedHashMap<>();
        tooMany.put("serviceId", serviceId);
        tooMany.put("tools", many);
        assertBusinessError(toolCall(agent.token(), "tool.batchUpsert", tooMany), 40001);
        assertThat(jdbc().queryForObject("SELECT COUNT(*) FROM mcp_tool WHERE name LIKE 'many.%'",
                Integer.class)).isZero();
        Map<String, Object> mismatch = new LinkedHashMap<>();
        mismatch.put("serviceId", serviceId);
        mismatch.put("tools", List.of(helloPayload("mismatch.tool", otherServiceId)));
        MvcResult mismatchResult = toolCall(agent.token(), "tool.batchUpsert", mismatch);
        assertThat(isError(mismatchResult)).isTrue();
        assertThat(toolJson(mismatchResult).get("failed").get(0).get("code").asInt()).isEqualTo(40001);
        assertThat(jdbc().queryForObject("SELECT COUNT(*) FROM mcp_tool WHERE name = 'mismatch.tool'",
                Integer.class)).isZero();

        // Audit matrix for tool writes and failures.
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_agent_audit WHERE tool_name = 'tool.upsert' AND action = 'CREATE'"
                        + " AND result = 'OK' AND target_type = 'TOOL' AND target_id = ?", Integer.class,
                helloId)).isEqualTo(1);
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_agent_audit WHERE tool_name = 'tool.upsert' AND action = 'UPDATE'"
                        + " AND result = 'OK' AND target_id = ?", Integer.class, helloId)).isEqualTo(2);
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_agent_audit WHERE tool_name = 'tool.delete' AND action = 'DELETE'"
                        + " AND result = 'OK' AND target_id = ?", Integer.class, helloId)).isEqualTo(2);
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_agent_audit WHERE tool_name = 'tool.batchUpsert' AND result = 'REJECTED'"
                        + " AND error_code = 40003", Integer.class)).isEqualTo(1);
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_agent_audit WHERE tool_name = 'tool.upsert' AND result = 'REJECTED'"
                        + " AND error_code = 40002", Integer.class)).isEqualTo(1);
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_agent_audit WHERE LENGTH(request_digest) <> 64", Integer.class)).isZero();
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_agent_audit WHERE request_digest LIKE '%agent-supplied%'",
                Integer.class)).isZero();
    }

    // ---- D. tool.test ---------------------------------------------------------

    @Test
    void toolTestRealOutboundInjectsCredentialsTruncatesPreviewAndHandlesTimeoutAndSsrf() throws Exception {
        String root = rootToken();
        String admin = createUser(root, "admin1", "ADMIN", "AdminPass123");
        long adminId = userId("admin1");
        AgentToken agent = createAgent(admin, "test agent");
        String base = upstreamBase();
        long serviceId = consoleService(admin, "Outbound Svc", "outbound", base, false,
                List.of(fixedHeaderAuth("X-Fixed", "fixedHeader", "svc-secret")));
        long helloId = Long.parseLong(toolJson(toolCall(agent.token(), "tool.upsert",
                helloPayload("out-hello", serviceId))).get("id").asString());

        // Success: 200, real outbound, fixed auth injected, preview returned,
        // no artifact and no data-plane TOOLS_CALL audit.
        long before = System.nanoTime();
        MvcResult helloResult = toolCall(agent.token(), "tool.test",
                Map.of("toolId", helloId, "arguments", Map.of("name", "world")));
        assertThat(isError(helloResult)).isFalse();
        JsonNode hello = toolJson(helloResult);
        assertThat(hello.get("statusCode").asInt()).isEqualTo(200);
        assertThat(hello.get("durationMs").asLong()).isGreaterThanOrEqualTo(0);
        assertThat(hello.get("bodyPreview").asString())
                .contains("\"method\":\"GET\"")
                .contains("/api/hello?name=world")
                .contains("\"fixedHeader\":\"svc-secret\"");
        assertThat(System.nanoTime() - before).isLessThan(Duration.ofSeconds(4).toNanos());
        assertThat(jdbc().queryForObject("SELECT COUNT(*) FROM mcp_artifact", Integer.class)).isZero();
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_operation_log WHERE action = 'TOOLS_CALL'", Integer.class)).isZero();
        auditBatchWriter.flushNow();
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_operation_log WHERE action = 'ADMIN_TOOL_TEST' AND source = 'MCP'"
                        + " AND result = 'SUCCESS' AND token_id = ? AND user_id = ? AND tool_id = ?"
                        + " AND service_id = ? AND method = 'tool.test'", Integer.class,
                agent.id(), adminId, helloId, serviceId)).isEqualTo(1);
        String detailExpr = "postgresql".equals(TEST_DIALECT)
                ? "CAST(detail_json AS TEXT)" : "CAST(detail_json AS CHAR)";
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_operation_log WHERE action = 'ADMIN_TOOL_TEST' AND ("
                        + detailExpr + " LIKE '%svc-secret%' OR " + detailExpr + " LIKE '%world%')",
                Integer.class)).isZero();
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_agent_audit WHERE tool_name = 'tool.test' AND action = 'TEST'"
                        + " AND target_type = 'TOOL' AND target_id = ? AND result = 'OK'", Integer.class,
                helloId)).isEqualTo(1);

        // Unknown tool -> 40401; missing required argument -> 40001.
        assertBusinessError(toolCall(agent.token(), "tool.test", Map.of("toolId", UNKNOWN_ID)), 40401);
        JsonNode missingArg = assertBusinessError(toolCall(agent.token(), "tool.test",
                Map.of("toolId", helloId, "arguments", Map.of())), 40001);
        assertThat(missingArg.get("message").asString()).contains("缺少必填参数");

        // Upstream 5xx is still a successful test call (isError=false).
        long failServiceId = consoleService(admin, "Fail Svc", "fail", base, false, null);
        long failToolId = Long.parseLong(toolJson(toolCall(agent.token(), "tool.upsert",
                toolPayload("out-fail", failServiceId, "/fail",
                        List.of(param("name", "name", "string", null, true, "name")), List.of()))).get("id").asString());
        MvcResult failResult = toolCall(agent.token(), "tool.test",
                Map.of("toolId", failToolId, "arguments", Map.of("name", "x")));
        assertThat(isError(failResult)).isFalse();
        JsonNode failure = toolJson(failResult);
        assertThat(failure.get("statusCode").asInt()).isEqualTo(503);
        assertThat(failure.get("bodyPreview").asString()).contains("upstream down");

        // SSRF: service URL with a disallowed port is rejected before any outbound.
        long blockedServiceId = consoleService(admin, "Blocked Svc", "blocked",
                "http://127.0.0.1:9/api", false, null);
        long blockedToolId = Long.parseLong(toolJson(toolCall(agent.token(), "tool.upsert",
                helloPayload("out-blocked", blockedServiceId))).get("id").asString());
        JsonNode ssrfError = assertBusinessError(toolCall(agent.token(), "tool.test",
                Map.of("toolId", blockedToolId, "arguments", Map.of("name", "x"))), 40001);
        assertThat(ssrfError.get("data").get("reason").asString()).isNotBlank();

        // 5s timeout -> 50002 (the upstream handler sleeps 7s).
        long slowServiceId = consoleService(admin, "Slow Svc", "slow", base, false, null);
        long slowToolId = Long.parseLong(toolJson(toolCall(agent.token(), "tool.upsert",
                toolPayload("out-slow", slowServiceId, "/slow",
                        List.of(param("name", "name", "string", null, true, "name")), List.of())))
                .get("id").asString());

        // 4KB preview cap: the /big handler returns 10 KB.
        long bigServiceId = consoleService(admin, "Big Svc", "big", base, false, null);
        long bigToolId = Long.parseLong(toolJson(toolCall(agent.token(), "tool.upsert",
                toolPayload("out-big", bigServiceId, "/big",
                        List.of(param("name", "name", "string", null, true, "name")), List.of()))).get("id").asString());
        JsonNode big = toolJson(toolCall(agent.token(), "tool.test",
                Map.of("toolId", bigToolId, "arguments", Map.of("name", "x"))));
        assertThat(big.get("statusCode").asInt()).isEqualTo(200);
        assertThat(big.get("bodyPreview").asString().getBytes(StandardCharsets.UTF_8).length).isLessThanOrEqualTo(4096);
        assertThat(big.get("bodyPreview").asString()).doesNotContain("TAIL-MARKER");

        long slowStart = System.nanoTime();
        MvcResult slowResult = toolCall(agent.token(), "tool.test",
                Map.of("toolId", slowToolId, "arguments", Map.of("name", "slow")));
        long slowElapsed = Duration.ofNanos(System.nanoTime() - slowStart).toMillis();
        JsonNode timeout = assertBusinessError(slowResult, 50002);
        assertThat(timeout.get("message").asString()).contains("超时");
        assertThat(slowElapsed).isBetween(4000L, 9000L);

        auditBatchWriter.flushNow();
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_operation_log WHERE action = 'ADMIN_TOOL_TEST'", Integer.class))
                .isEqualTo(6);
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_operation_log WHERE action = 'ADMIN_TOOL_TEST' AND result = 'SUCCESS'",
                Integer.class)).isEqualTo(3);
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_operation_log WHERE action = 'ADMIN_TOOL_TEST' AND result = 'FAIL'"
                        + " AND error_code = '40001'", Integer.class)).isEqualTo(2);
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_operation_log WHERE action = 'ADMIN_TOOL_TEST' AND result = 'FAIL'"
                        + " AND error_code = '50002'", Integer.class)).isEqualTo(1);
    }

    // ---- E. rate limits -------------------------------------------------------

    @Test
    void rateLimitsArePerTokenPerClassWithRetryAfterAndAudited() throws Exception {
        String root = rootToken();
        String admin = createUser(root, "admin1", "ADMIN", "AdminPass123");
        AgentToken agent1 = createAgent(admin, "rate one");
        AgentToken agent2 = createAgent(admin, "rate two");
        awaitStableMinute();
        long minute = clock.millis() / 60_000L;
        String writeKey = "mcp:agent:rl:" + agent1.id() + ":write:" + minute;
        String readKey = "mcp:agent:rl:" + agent1.id() + ":read:" + minute;
        String testKey = "mcp:agent:rl:" + agent1.id() + ":test:" + minute;

        // Write quota 60/min: 59 pre-seeded -> 60th allowed, 61st limited.
        redis.opsForValue().set(writeKey, "59", Duration.ofSeconds(120));
        assertThat(isError(toolCall(agent1.token(), "service.delete", Map.of("serviceId", UNKNOWN_ID)))).isFalse();
        MvcResult writeLimited = toolCall(agent1.token(), "service.delete", Map.of("serviceId", UNKNOWN_ID));
        assertLimited(writeLimited);
        assertThat(redis.opsForValue().get(writeKey)).isEqualTo("61");

        // Another token has its own bucket.
        assertThat(isError(toolCall(agent2.token(), "service.delete", Map.of("serviceId", UNKNOWN_ID)))).isFalse();

        // Read quota 300/min, isolated from the write bucket.
        redis.opsForValue().set(readKey, "299", Duration.ofSeconds(120));
        assertThat(isError(toolCall(agent1.token(), "service.list", Map.of()))).isFalse();
        assertLimited(toolCall(agent1.token(), "service.list", Map.of()));

        // tool.test quota 20/min (the 20th call proceeds to business 40401).
        redis.opsForValue().set(testKey, "19", Duration.ofSeconds(120));
        assertBusinessError(toolCall(agent1.token(), "tool.test", Map.of("toolId", UNKNOWN_ID)), 40401);
        assertLimited(toolCall(agent1.token(), "tool.test", Map.of("toolId", UNKNOWN_ID)));
        assertThat(redis.opsForValue().get(testKey)).isEqualTo("21");

        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_agent_audit WHERE tool_name = 'service.delete' AND action = 'DELETE'"
                        + " AND result = 'REJECTED' AND error_code = 42901", Integer.class)).isEqualTo(1);
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_agent_audit WHERE tool_name = 'service.list' AND result = 'REJECTED'"
                        + " AND error_code = 42901", Integer.class)).isEqualTo(1);
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_agent_audit WHERE tool_name = 'tool.test' AND action = 'TEST'"
                        + " AND result = 'REJECTED' AND error_code = 42901", Integer.class)).isEqualTo(1);
    }

    // ---- helpers --------------------------------------------------------------

    private record AgentToken(String token, long id) {
    }

    private void assertLimited(MvcResult result) throws Exception {
        JsonNode error = assertBusinessError(result, 42901);
        assertThat(error.get("message").asString()).isEqualTo("rate limited");
        long retryAfter = error.get("retryAfterMs").asLong();
        assertThat(retryAfter).isBetween(1L, 60_000L);
        assertThat(error.get("data").get("retryAfterMs").asLong()).isEqualTo(retryAfter);
    }

    private void awaitStableMinute() throws InterruptedException {
        long remaining = 60_000L - (clock.millis() % 60_000L);
        if (remaining < 5_000L) {
            Thread.sleep(remaining + 150L);
        }
    }

    private MvcResult toolCall(String agentToken, String tool, Map<String, Object> arguments) throws Exception {
        LinkedHashMap<String, Object> params = new LinkedHashMap<>();
        params.put("name", tool);
        params.put("arguments", arguments == null ? Map.of() : arguments);
        return adminCall(rpcRequest("tools/call", params, null), "tools/call", tool, agentToken);
    }

    private String textOf(MvcResult result) throws Exception {
        return body(result).get("result").get("content").get(0).get("text").asString();
    }

    private JsonNode toolJson(MvcResult result) throws Exception {
        return JSON.readTree(textOf(result));
    }

    private static boolean isError(MvcResult result) throws Exception {
        return body(result).get("result").get("isError").asBoolean();
    }

    private JsonNode assertBusinessError(MvcResult result, int code) throws Exception {
        assertThat(result.getResponse().getStatus())
                .as(result.getResponse().getContentAsString()).isEqualTo(200);
        assertThat(isError(result)).as(result.getResponse().getContentAsString()).isTrue();
        JsonNode error = toolJson(result);
        assertThat(error.get("code").asInt()).as(error.toString()).isEqualTo(code);
        return error;
    }

    private static void assertRpcError(MvcResult result, int status, int code) throws Exception {
        assertThat(result.getResponse().getStatus())
                .as("HTTP status, body=%s", result.getResponse().getContentAsString()).isEqualTo(status);
        assertThat(body(result).get("error").get("code").asInt())
                .as("JSON-RPC code, body=%s", result.getResponse().getContentAsString()).isEqualTo(code);
    }

    private MvcResult adminCall(String body, String methodHeader, String nameHeader, String auth)
            throws Exception {
        var builder = request(HttpMethod.POST, "/admin/mcp")
                .contentType(MediaType.APPLICATION_JSON)
                .header("Accept", ACCEPT)
                .header("MCP-Protocol-Version", VERSION)
                .header("Mcp-Method", methodHeader)
                .content(body);
        if (nameHeader != null) {
            builder.header("Mcp-Name", nameHeader);
        }
        if (auth != null) {
            builder.header("Authorization", "Bearer " + auth);
        }
        return mockMvc.perform(builder).andReturn();
    }

    private static String rpcRequest(String method, Map<String, Object> params, Map<String, Object> clientInfo) {
        LinkedHashMap<String, Object> p = new LinkedHashMap<>();
        if (params != null) {
            p.putAll(params);
        }
        LinkedHashMap<String, Object> meta = new LinkedHashMap<>();
        meta.put("io.modelcontextprotocol/protocolVersion", VERSION);
        meta.put("io.modelcontextprotocol/clientCapabilities", Map.of());
        if (clientInfo != null) {
            meta.put("io.modelcontextprotocol/clientInfo", clientInfo);
        }
        p.put("_meta", meta);
        LinkedHashMap<String, Object> body = new LinkedHashMap<>();
        body.put("jsonrpc", "2.0");
        body.put("id", 1);
        body.put("method", method);
        body.put("params", p);
        return JSON.writeValueAsString(body);
    }

    private AgentToken createAgent(String adminJwt, String name) throws Exception {
        MvcResult result = authPost(adminJwt, "/api/v1/access/agent-tokens", Map.of("name", name));
        assertCode(result, 200, 20000);
        JsonNode data = body(result).get("data");
        return new AgentToken(data.get("token").asString(),
                Long.parseLong(data.get("agentToken").get("id").asString()));
    }

    private long consoleService(String jwt, String name, String shortName, String urlPrefix,
                                boolean enabled, List<Map<String, Object>> authParams) throws Exception {
        LinkedHashMap<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("shortName", shortName);
        body.put("urlPrefix", urlPrefix);
        body.put("description", name + " console");
        body.put("enabled", enabled);
        body.put("authParams", authParams == null ? List.of() : authParams);
        MvcResult result = authPost(jwt, "/api/v1/services", body);
        assertCode(result, 200, 20000);
        return Long.parseLong(body(result).get("data").get("id").asString());
    }

    private static Map<String, Object> serviceInput(
            String name, String shortName, String urlPrefix, String description, Integer expectedVersion) {
        LinkedHashMap<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("shortName", shortName);
        body.put("urlPrefix", urlPrefix);
        body.put("description", description);
        if (expectedVersion != null) {
            body.put("expectedVersion", expectedVersion);
        }
        return body;
    }

    private static Map<String, Object> serviceInputWithAuth(
            String name, String shortName, String urlPrefix, List<Map<String, Object>> authParams) {
        LinkedHashMap<String, Object> body = new LinkedHashMap<>(
                serviceInput(name, shortName, urlPrefix, "auth attempt", null));
        body.put("authParams", authParams);
        return body;
    }

    private static Map<String, Object> fixedHeaderAuth(String originName, String mcpName, String value) {
        LinkedHashMap<String, Object> param = new LinkedHashMap<>();
        param.put("location", "HEADER");
        param.put("originName", originName);
        param.put("mcpName", mcpName);
        param.put("description", "fixed credential");
        param.put("value", value);
        param.put("sensitive", true);
        param.put("relation", "AND");
        return param;
    }

    private static Map<String, Object> helloPayload(String name, Long serviceId) {
        return toolPayload(name, serviceId, "/hello",
                List.of(param("name", "name", "string", null, true, "name to greet")), List.of());
    }

    private static Map<String, Object> toolPayload(
            String name, Long serviceId, String originPath,
            List<Map<String, Object>> queryParams, List<Map<String, Object>> headers) {
        LinkedHashMap<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("description", name + " description");
        body.put("httpMethod", "GET");
        if (serviceId != null) {
            body.put("serviceId", serviceId);
        }
        body.put("originPath", originPath);
        LinkedHashMap<String, Object> requestBody = new LinkedHashMap<>();
        requestBody.put("headers", headers);
        requestBody.put("cookies", List.of());
        requestBody.put("queryParams", queryParams);
        requestBody.put("requestBody", Map.of("type", "none", "params", List.of()));
        body.put("request", requestBody);
        body.put("response", Map.of("success", Map.of("type", "json")));
        return body;
    }

    private static Map<String, Object> param(
            String originName, String mcpName, String type, String value,
            boolean required, String description) {
        LinkedHashMap<String, Object> param = new LinkedHashMap<>();
        param.put("originName", originName);
        param.put("mcpName", mcpName);
        param.put("type", type);
        param.put("required", required);
        param.put("description", description);
        param.put("sensitive", false);
        if (value != null) {
            param.put("value", value);
        }
        return param;
    }

    private static String upstreamBase() {
        return "http://127.0.0.1:" + UPSTREAM_PORT + "/api";
    }

    private static String sha256Hex(String text) {
        try {
            byte[] hash = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                hex.append(Character.forDigit((b >> 4) & 0xf, 16));
                hex.append(Character.forDigit(b & 0xf, 16));
            }
            return hex.toString();
        } catch (java.security.NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private String createUser(String root, String username, String role, String password) throws Exception {
        MvcResult created = authPost(root, "/api/v1/users", Map.of(
                "username", username, "displayName", username, "role", role, "password", password));
        assertCode(created, 200, 20000);
        long id = Long.parseLong(body(created).get("data").get("id").asString());
        jdbc().update("UPDATE mcp_user SET must_change_password = FALSE WHERE id = ?", id);
        return loginToken("default", username, password);
    }

    private String rootToken() throws Exception {
        return loginToken("default", ROOT_USERNAME, ROOT_PASSWORD);
    }

    private MvcResult authGet(String token, String path) throws Exception {
        return mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(path)
                .header("Authorization", "Bearer " + token)).andReturn();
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

    private static void assertCode(MvcResult result, int httpStatus, int code) throws Exception {
        assertThat(result.getResponse().getStatus())
                .as("HTTP status, body=%s", result.getResponse().getContentAsString()).isEqualTo(httpStatus);
        assertThat(body(result).get("code").asInt())
                .as("business code, body=%s", result.getResponse().getContentAsString()).isEqualTo(code);
    }

    // ---- loopback upstream + SSRF seam ---------------------------------------

    private static int freePort() {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        } catch (IOException ex) {
            throw new ExceptionInInitializerError(ex);
        }
    }

    private static HttpServer startUpstream() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", UPSTREAM_PORT), 0);
            server.setExecutor(Executors.newCachedThreadPool(runnable -> {
                Thread thread = new Thread(runnable, "admin-mcp-upstream");
                thread.setDaemon(true);
                return thread;
            }));
            server.createContext("/api/hello", exchange -> {
                String fixed = exchange.getRequestHeaders().getFirst("X-Fixed");
                String body = "{\"method\":\"" + exchange.getRequestMethod() + "\",\"uri\":\""
                        + exchange.getRequestURI() + "\",\"fixedHeader\":\""
                        + (fixed == null ? "" : fixed) + "\"}";
                respond(exchange, 200, "application/json", body);
            });
            server.createContext("/api/fail", exchange ->
                    respond(exchange, 503, "text/plain", "upstream down"));
            server.createContext("/api/big", exchange -> {
                String big = "{\"data\":\"" + "x".repeat(10_000) + "\",\"tail\":\"TAIL-MARKER\"}";
                respond(exchange, 200, "application/json", big);
            });
            server.createContext("/api/slow", exchange -> {
                try {
                    Thread.sleep(7_000L);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
                try {
                    respond(exchange, 200, "application/json", "{\"slow\":true}");
                } catch (IOException ignored) {
                    // client already timed out
                }
            });
            server.start();
            return server;
        } catch (IOException ex) {
            throw new ExceptionInInitializerError(ex);
        }
    }

    private static void respond(HttpExchange exchange, int status, String contentType, String body)
            throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", contentType);
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }
}
