package com.veronicadavichi.mcprestbridge.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.veronicadavichi.mcprestbridge.auth.AuthContext.Principal;
import com.veronicadavichi.mcprestbridge.auth.UserStatusCache;
import com.veronicadavichi.mcprestbridge.common.BizException;
import com.veronicadavichi.mcprestbridge.common.ErrorCode;
import com.veronicadavichi.mcprestbridge.modules.auth.dto.ChangePasswordRequest;
import com.veronicadavichi.mcprestbridge.modules.auth.service.AuthService;
import com.veronicadavichi.mcprestbridge.modules.tenant.mapper.TenantMapper;
import com.veronicadavichi.mcprestbridge.modules.user.mapper.UserMapper;
import com.veronicadavichi.mcprestbridge.support.AbstractJwtIntegrationTest;
import java.time.Clock;
import java.time.Duration;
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

class AuthPermissionIntegrationTest extends AbstractJwtIntegrationTest {

    @Autowired
    private StringRedisTemplate redis;

    @Autowired
    private UserMapper userMapper;

    @Autowired
    private TenantMapper tenantMapper;

    @Autowired
    private Clock clock;

    @Autowired
    private AuthService authService;

    @Test
    void tenantLifecycleValidationAndRoleMatrix() throws Exception {
        String root = rootToken();
        MvcResult initial = authGet(root, "/api/v1/tenants");
        assertThat(initial.getResponse().getStatus()).isEqualTo(200);
        assertThat(body(initial).get("data").get("total").asLong()).isEqualTo(1);
        assertThat(body(initial).get("data").get("list").get(0).get("code").asString()).isEqualTo("default");

        assertCode(authPost(root, "/api/v1/tenants", Map.of("code", "A", "name", "x")), 400, 40001);
        assertCode(authPost(root, "/api/v1/tenants", Map.of(
                "code", "onlyadmin", "name", "OnlyAdmin", "adminUsername", "boss1")), 400, 40001);
        assertCode(authPost(root, "/api/v1/tenants", Map.of(
                "code", "expired", "name", "Expired",
                "expiresAt", Instant.now().minusSeconds(60).toString())), 400, 40001);

        MvcResult created = authPost(root, "/api/v1/tenants", Map.of(
                "code", "acme", "name", "Acme",
                "adminUsername", "boss", "adminPassword", "BossPass123"));
        assertCode(created, 200, 20000);
        JsonNode tenant = body(created).get("data");
        String acmeId = tenant.get("id").asString();
        long acmeTenantId = Long.parseLong(acmeId);
        assertThat(tenant.get("code").asString()).isEqualTo("acme");
        assertThat(tenant.get("version").asInt()).isZero();
        assertThat(tenant.get("adminUserId").asString()).isNotBlank();
        assertThat(jdbc().queryForObject(
                "SELECT role FROM mcp_user WHERE id = ?", String.class,
                Long.parseLong(tenant.get("adminUserId").asString()))).isEqualTo("SUPER_ADMIN");
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_user WHERE id = ? AND must_change_password = TRUE",
                Integer.class, Long.parseLong(tenant.get("adminUserId").asString()))).isEqualTo(1);
        assertThat(jdbc().queryForObject(
                "SELECT tenant_id FROM mcp_user WHERE id = ?", Long.class,
                Long.parseLong(tenant.get("adminUserId").asString()))).isEqualTo(acmeTenantId);

        assertCode(authPost(root, "/api/v1/tenants", Map.of("code", "acme", "name", "Acme Two")), 400, 40002);
        assertCode(authPost(root, "/api/v1/tenants", Map.of("code", "acme2", "name", "Acme")), 400, 40002);

        MvcResult updated = authPut(root, "/api/v1/tenants/" + acmeId, Map.of(
                "name", "Acme Corp", "expiresAt", Instant.now().plusSeconds(3600).toString(), "version", 0));
        assertCode(updated, 200, 20000);
        assertThat(body(updated).get("data").get("name").asString()).isEqualTo("Acme Corp");
        assertThat(body(updated).get("data").get("version").asInt()).isEqualTo(1);
        assertThat(body(updated).get("data").get("expiresAt").isNull()).isFalse();

        MvcResult stale = authPut(root, "/api/v1/tenants/" + acmeId, Map.of("name", "Stale", "version", 0));
        assertCode(stale, 409, 40901);
        assertThat(body(stale).get("data").get("current").get("version").asInt()).isEqualTo(1);
        assertCode(authPut(root, "/api/v1/tenants/" + acmeId, Map.of(
                "code", "changed", "version", 1)), 400, 40001);
        // Explicit JSON null is needed to clear expiresAt.
        MvcResult clearedNull = mockMvc.perform(put("/api/v1/tenants/" + acmeId)
                        .header("Authorization", "Bearer " + root)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"expiresAt\":null,\"version\":1}"))
                .andReturn();
        assertCode(clearedNull, 200, 20000);
        assertThat(body(clearedNull).get("data").get("expiresAt").isNull()).isTrue();
        assertThat(body(clearedNull).get("data").get("version").asInt()).isEqualTo(2);

        assertCode(authPatch(root, "/api/v1/tenants/1/status", Map.of("status", "SUSPENDED")), 403, 40300);
        assertCode(authPatch(root, "/api/v1/tenants/" + acmeId + "/status", Map.of("status", "SUSPENDED")),
                200, 20000);
        assertCode(authPostPublic("/api/v1/auth/login", Map.of(
                "tenantCode", "acme", "username", "boss", "password", "BossPass123")), 401, 40100);

        // Reactivate and login as the tenant SUPER_ADMIN.
        assertCode(authPatch(root, "/api/v1/tenants/" + acmeId + "/status", Map.of("status", "ACTIVE")),
                200, 20000);
        long bossId = Long.parseLong(tenant.get("adminUserId").asString());
        clearMustChange(bossId, acmeTenantId);
        String boss = loginToken("acme", "boss", "BossPass123");
        assertCode(authGet(boss, "/api/v1/tenants"), 403, 40300);
        assertCode(authPost(boss, "/api/v1/tenants", Map.of("code", "x1", "name", "X1")), 403, 40300);
        MvcResult bossUsers = authGet(boss, "/api/v1/users");
        assertCode(bossUsers, 200, 20000);
        assertThat(body(bossUsers).get("data").get("total").asLong()).isEqualTo(1);
        assertThat(body(bossUsers).get("data").get("list").get(0).get("username").asString()).isEqualTo("boss");
        // SUPER_ADMIN can create an ADMIN in its own tenant.
        assertCode(authPost(boss, "/api/v1/users", Map.of(
                "username", "acmeadmin", "displayName", "Acme Admin", "role", "ADMIN",
                "password", "AdminPass123")), 200, 20000);

        // Suspend acme again: the existing JWT is rejected immediately and login fails.
        assertCode(authPatch(root, "/api/v1/tenants/" + acmeId + "/status", Map.of("status", "SUSPENDED")),
                200, 20000);
        assertCode(authGet(boss, "/api/v1/users"), 401, 40100);
        assertCode(authPostPublic("/api/v1/auth/login", Map.of(
                "tenantCode", "acme", "username", "boss", "password", "BossPass123")), 401, 40100);
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_operation_log WHERE action = 'TENANT_CREATE'", Integer.class))
                .isEqualTo(1);
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_operation_log WHERE action = 'TENANT_UPDATE'", Integer.class))
                .isGreaterThanOrEqualTo(1);
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_operation_log WHERE action = 'TENANT_STATUS'", Integer.class))
                .isGreaterThanOrEqualTo(2);
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_operation_log WHERE " + detailExpr() + " LIKE ?",
                Integer.class, "%BossPass123%")).isZero();
    }

    @Test
    void userLifecycleRulesTemporaryPasswordAndImmediateInvalidation() throws Exception {
        String root = rootToken();
        assertCode(authPost(root, "/api/v1/users", Map.of(
                "username", "bob", "displayName", "Bob", "role", "USER", "password", "short")), 400, 40001);
        assertCode(authPost(root, "/api/v1/users", Map.of(
                "username", "bob", "displayName", "Bob", "role", "ROOT", "password", "BobPass123")), 400, 40001);
        assertCode(authPost(root, "/api/v1/users", Map.of(
                "username", "bob", "displayName", "Bob", "role", "SUPER_ADMIN", "password", "BobPass123")), 400, 40001);

        MvcResult created = authPost(root, "/api/v1/users", Map.of(
                "username", "Bob", "displayName", "Bob", "role", "USER",
                "email", "bob@example.test", "password", "BobPass123"));
        // Bob is not created by the failure above; usernames are lower-cased.
        assertCode(created, 200, 20000);
        JsonNode bob = body(created).get("data");
        String bobId = bob.get("id").asString();
        assertThat(bob.get("username").asString()).isEqualTo("bob");
        assertThat(bob.get("mustChangePassword").asBoolean()).isTrue();
        assertThat(bob.get("temporaryPassword").isNull()).isTrue();
        assertThat(body(created).toString()).doesNotContain("BobPass123", "$2a$");
        assertCode(authPost(root, "/api/v1/users", Map.of(
                "username", "bob", "displayName", "Bob", "role", "USER", "password", "BobPass123")), 400, 40002);

        MvcResult tempCreated = authPost(root, "/api/v1/users", Map.of(
                "username", "tempuser", "displayName", "Temp", "role", "USER"));
        assertCode(tempCreated, 200, 20000);
        String temporary = body(tempCreated).get("data").get("temporaryPassword").asString();
        assertThat(temporary).hasSize(12);
        assertThat(passwordService.satisfiesPolicy(temporary)).isTrue();
        assertThat(jdbc().queryForObject(
                "SELECT password_hash FROM mcp_user WHERE username = 'tempuser'", String.class))
                .isNotEqualTo(temporary);
        MvcResult list = authGet(root, "/api/v1/users?keyword=temp");
        assertThat(list.getResponse().getContentAsString()).doesNotContain(temporary);

        // Update: displayName + email, and explicit null clears email.
        MvcResult updated = authPut(root, "/api/v1/users/" + bobId, Map.of("displayName", "Bobby"));
        assertCode(updated, 200, 20000);
        assertThat(body(updated).get("data").get("displayName").asString()).isEqualTo("Bobby");
        MvcResult emailCleared = mockMvc.perform(put("/api/v1/users/" + bobId)
                        .header("Authorization", "Bearer " + root)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":null}"))
                .andReturn();
        assertCode(emailCleared, 200, 20000);
        assertThat(body(emailCleared).get("data").get("email").isNull()).isTrue();

        // ROOT cannot be edited, disabled or reset.
        long rootId = rootUserId();
        assertCode(authPut(root, "/api/v1/users/" + rootId, Map.of("displayName", "X")), 403, 40300);
        assertCode(authPatch(root, "/api/v1/users/" + rootId + "/status", Map.of("status", "DISABLED")), 403, 40300);
        assertCode(authPost(root, "/api/v1/users/" + rootId + "/password/reset", Map.of()), 403, 40300);

        // A SUPER_ADMIN cannot change its own role or disable itself.
        assertCode(authPost(root, "/api/v1/tenants", Map.of(
                "code", "selfcheck", "name", "SelfCheck",
                "adminUsername", "sa1", "adminPassword", "SaPass1234")), 200, 20000);
        long saId = userId("sa1");
        clearMustChange(saId, jdbc().queryForObject(
                "SELECT tenant_id FROM mcp_user WHERE id = ?", Long.class, saId));
        String sa = loginToken("selfcheck", "sa1", "SaPass1234");
        assertCode(authPut(sa, "/api/v1/users/" + saId, Map.of("role", "ADMIN")), 400, 40003);
        assertCode(authPatch(sa, "/api/v1/users/" + saId + "/status", Map.of("status", "DISABLED")), 400, 40003);

        // Disabling a user invalidates its JWT and disables its api-key immediately.
        clearMustChange(Long.parseLong(bobId), 1L);
        String bobToken = loginToken("default", "bob", "BobPass123");
        MvcResult key = authPost(bobToken, "/api/v1/access/api-keys", Map.of("name", "bob-key"));
        assertCode(key, 200, 20000);
        String bobApiKey = body(key).get("data").get("token").asString();
        assertThat(apiKeyAuthenticator.authenticate(bobApiKey, "10.0.0.1").userId())
                .isEqualTo(Long.parseLong(bobId));

        assertCode(authPatch(root, "/api/v1/users/" + bobId + "/status", Map.of("status", "DISABLED")),
                200, 20000);
        assertCode(authGet(bobToken, "/api/v1/auth/me"), 401, 40100);
        assertThatThrownBy(() -> apiKeyAuthenticator.authenticate(bobApiKey, "10.0.0.1"))
                .isInstanceOf(BizException.class);
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_client_token WHERE user_id = ? AND status = 'DISABLED'",
                Integer.class, Long.parseLong(bobId))).isEqualTo(1);
        assertCode(authPostPublic("/api/v1/auth/login", Map.of(
                "tenantCode", "default", "username", "bob", "password", "BobPass123")), 401, 40100);

        // Re-enabling does not reactivate the api-key.
        assertCode(authPatch(root, "/api/v1/users/" + bobId + "/status", Map.of("status", "ACTIVE")),
                200, 20000);
        assertThatThrownBy(() -> apiKeyAuthenticator.authenticate(bobApiKey, "10.0.0.1"))
                .isInstanceOf(BizException.class);
        String bobAgain = loginToken("default", "bob", "BobPass123");
        assertThat(bobAgain).isNotBlank();
        assertCode(authGet(bobAgain, "/api/v1/services"), 200, 20000);

        // Reset password: temporary password only in the response, forces change again.
        MvcResult reset = authPost(root, "/api/v1/users/" + bobId + "/password/reset", Map.of());
        assertCode(reset, 200, 20000);
        String resetTemp = body(reset).get("data").get("temporaryPassword").asString();
        assertThat(resetTemp).hasSize(12);
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_user WHERE id = ? AND must_change_password = TRUE",
                Integer.class, Long.parseLong(bobId))).isEqualTo(1);
        assertCode(authPostPublic("/api/v1/auth/login", Map.of(
                "tenantCode", "default", "username", "bob", "password", "BobPass123")), 401, 40100);
        LoginOutcome tempLogin = login("default", "bob", resetTemp);
        assertThat(tempLogin.body().get("data").get("mustChangePassword").asBoolean()).isTrue();

        // SSO users cannot reset or change passwords (40003).
        MvcResult ssoCreate = authPost(root, "/api/v1/users", Map.of(
                "username", "ssouser", "displayName", "SSO", "role", "USER", "password", "SsoPass123"));
        assertCode(ssoCreate, 200, 20000);
        long ssoId = Long.parseLong(body(ssoCreate).get("data").get("id").asString());
        jdbc().update("UPDATE mcp_user SET auth_source = 'SSO', password_hash = NULL WHERE id = ?", ssoId);
        assertCode(authPost(root, "/api/v1/users/" + ssoId + "/password/reset", Map.of()), 400, 40003);
        userStatusCache.invalidateAndBroadcast(ssoId, 1L);
        assertCode(authPostPublic("/api/v1/auth/login", Map.of(
                "tenantCode", "default", "username", "ssouser", "password", "SsoPass123")), 401, 40100);
        ChangePasswordRequest change = new ChangePasswordRequest();
        change.setOldPassword("SsoPass123");
        change.setNewPassword("NewSsoPass123");
        Principal ssoPrincipal = new Principal(
                ssoId, "ssouser", "SSO", "USER", 1L, "default", "CONSOLE", null, null, false);
        assertThatThrownBy(() -> authService.changePassword(ssoPrincipal, change))
                .isInstanceOfSatisfying(BizException.class,
                        ex -> assertThat(ex.errorCode()).isEqualTo(ErrorCode.STATE_NOT_ALLOWED));

        // Role change takes effect on the next request through cache invalidation.
        clearMustChange(Long.parseLong(bobId), 1L);
        String bobRoleToken = loginToken("default", "bob", resetTemp);
        assertCode(authGet(bobRoleToken, "/api/v1/users"), 403, 40300);
        assertCode(authPut(root, "/api/v1/users/" + bobId, Map.of("role", "ADMIN")), 200, 20000);
        assertCode(authGet(bobRoleToken, "/api/v1/users"), 200, 20000);

        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_operation_log WHERE action = 'USER_CREATE'", Integer.class))
                .isGreaterThanOrEqualTo(3);
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_operation_log WHERE action = 'USER_PASSWORD_RESET'", Integer.class))
                .isEqualTo(1);
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_operation_log WHERE " + detailExpr() + " LIKE ?",
                Integer.class, "%" + resetTemp + "%")).isZero();
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_operation_log WHERE " + detailExpr() + " LIKE ?",
                Integer.class, "%BobPass123%")).isZero();
    }

    @Test
    void resourceWritePermissionMatrix() throws Exception {
        String root = rootToken();
        authPost(root, "/api/v1/users", Map.of(
                "username", "admin1", "displayName", "Admin", "role", "ADMIN", "password", "AdminPass123"));
        authPost(root, "/api/v1/users", Map.of(
                "username", "user1", "displayName", "User", "role", "USER", "password", "UserPass123"));
        long adminId = userId("admin1");
        long userId = userId("user1");
        clearMustChange(adminId, 1L);
        clearMustChange(userId, 1L);
        String admin = loginToken("default", "admin1", "AdminPass123");
        String user = loginToken("default", "user1", "UserPass123");

        Map<String, Object> tag = Map.of("name", "PermTag", "color", "#1677FF");
        Map<String, Object> service = Map.of(
                "name", "Perm Svc", "shortName", "perm", "urlPrefix", "http://example.test/api", "enabled", true);
        Map<String, Object> tool = Map.of();

        // ADMIN can write; USER is forbidden on every resource write path.
        assertCode(authPost(admin, "/api/v1/tags", tag), 200, 20000);
        MvcResult adminService = authPost(admin, "/api/v1/services", service);
        assertCode(adminService, 200, 20000);
        String serviceId = body(adminService).get("data").get("id").asString();
        assertCode(authPost(user, "/api/v1/tags", Map.of("name", "Denied", "color", "#1677FF")), 403, 40300);
        assertCode(authPost(user, "/api/v1/services", Map.of(
                "name", "Denied Svc", "shortName", "deny", "urlPrefix", "http://example.test/api")), 403, 40300);
        assertCode(authPost(user, "/api/v1/tools", tool), 403, 40300);
        assertCode(authPost(user, "/api/v1/tools/batch/delete", Map.of("items", List.of())), 403, 40300);
        assertCode(authPost(user, "/api/v1/services/test-connection", Map.of()), 403, 40300);
        assertCode(mockMvc.perform(get("/api/v1/apifox/projects")).andReturn(), 401, 40100);
        assertCode(mockMvc.perform(get("/api/v1/apifox/projects")
                        .header("Authorization", "Bearer " + user)
                        .header("X-Apifox-Access-Token", "ignored-by-rbac"))
                .andReturn(), 403, 40300);
        assertCode(mockMvc.perform(post("/api/v1/services/" + serviceId + "/imports/apifox")
                        .header("Authorization", "Bearer " + user)
                        .header("X-Apifox-Access-Token", "ignored-by-rbac")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"projectId\":\"9191073\",\"moduleId\":\"9120425\"}"))
                .andReturn(), 403, 40300);
        MvcResult importDenied = mockMvc.perform(
                        org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                                .multipart("/api/v1/services/" + serviceId + "/imports")
                                .file(new org.springframework.mock.web.MockMultipartFile(
                                        "file", "spec.json", "application/json", "{}".getBytes()))
                                .header("Authorization", "Bearer " + user))
                .andReturn();
        assertCode(importDenied, 403, 40300);

        // Reads and non-mutating tool previews/export remain available to USER.
        assertCode(authGet(user, "/api/v1/services"), 200, 20000);
        assertCode(authGet(user, "/api/v1/tags"), 200, 20000);
        assertCode(authGet(user, "/api/v1/tools"), 200, 20000);
        assertCode(authPost(user, "/api/v1/tools/curl-preview", Map.of(
                "seq", 1, "httpMethod", "GET", "path", "/ping")), 200, 20000);

        // ADMIN is read-only for users; USER cannot read them.
        assertCode(authGet(admin, "/api/v1/users"), 200, 20000);
        assertCode(authPost(admin, "/api/v1/users", Map.of(
                "username", "newbie", "displayName", "New", "role", "USER", "password", "NewPass123")),
                403, 40300);
        assertCode(authGet(user, "/api/v1/users"), 403, 40300);
    }

    @Test
    void userStatusCacheBroadcastsAndFallsBackToTtl() throws Exception {
        String root = rootToken();
        authPost(root, "/api/v1/users", Map.of(
                "username", "cacheuser", "displayName", "Cache", "role", "USER", "password", "CachePass123"));
        long cacheUserId = userId("cacheuser");
        clearMustChange(cacheUserId, 1L);

        UserStatusCache second = new UserStatusCache(
                clock, redis, userMapper, tenantMapper, Duration.ofSeconds(60));
        UserStatusCache shortTtl = new UserStatusCache(
                clock, redis, userMapper, tenantMapper, Duration.ofMillis(300));
        second.afterPropertiesSet();
        shortTtl.afterPropertiesSet();
        try {
            assertThat(second.get(cacheUserId).role()).isEqualTo("USER");
            assertThat(shortTtl.get(cacheUserId).role()).isEqualTo("USER");

            assertCode(authPut(root, "/api/v1/users/" + cacheUserId, Map.of("role", "ADMIN")), 200, 20000);
            boolean broadcastSeen = false;
            for (int i = 0; i < 60; i++) {
                if ("ADMIN".equals(second.get(cacheUserId).role())) {
                    broadcastSeen = true;
                    break;
                }
                Thread.sleep(50L);
            }
            assertThat(broadcastSeen).as("second cache instance should observe the Redis broadcast").isTrue();

            // TTL fallback: a direct DB change becomes visible after the short TTL.
            jdbc().update("UPDATE mcp_user SET role = 'USER' WHERE id = ?", cacheUserId);
            Thread.sleep(400L);
            assertThat(shortTtl.get(cacheUserId).role()).isEqualTo("USER");
        } finally {
            second.destroy();
            shortTtl.destroy();
        }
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

    private MvcResult authPostPublic(String path, Object payload) throws Exception {
        return mockMvc.perform(post(path)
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

    private static void assertCode(MvcResult result, int httpStatus, int code) throws Exception {
        assertThat(result.getResponse().getStatus())
                .as("HTTP status, body=%s", result.getResponse().getContentAsString())
                .isEqualTo(httpStatus);
        assertThat(body(result).get("code").asInt())
                .as("business code, body=%s", result.getResponse().getContentAsString())
                .isEqualTo(code);
    }
}
