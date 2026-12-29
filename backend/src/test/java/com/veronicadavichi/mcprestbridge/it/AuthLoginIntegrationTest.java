package com.veronicadavichi.mcprestbridge.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.veronicadavichi.mcprestbridge.support.AbstractJwtIntegrationTest;
import jakarta.servlet.http.Cookie;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

class AuthLoginIntegrationTest extends AbstractJwtIntegrationTest {

    @Test
    void loginIssuesSecureCookieMeWorksAndLogoutClearsIt() throws Exception {
        LoginOutcome outcome = login("default", ROOT_USERNAME, ROOT_PASSWORD);
        String setCookie = outcome.response().getHeaders("Set-Cookie").stream()
                .filter(header -> header.startsWith("mcp_console_jwt="))
                .findFirst().orElseThrow();
        assertThat(setCookie).contains("HttpOnly", "Path=/", "SameSite=Lax", "Max-Age=604800");
        assertThat(setCookie).doesNotContain("Secure");
        JsonNode data = outcome.body().get("data");
        assertThat(data.get("userId").asString()).isEqualTo(String.valueOf(rootUserId()));
        assertThat(data.get("username").asString()).isEqualTo("root");
        assertThat(data.get("displayName").asString()).isEqualTo("root");
        assertThat(data.get("role").asString()).isEqualTo("ROOT");
        assertThat(data.get("tenantId").asString()).isEqualTo("1");
        assertThat(data.get("tenantCode").asString()).isEqualTo("default");
        assertThat(data.get("mustChangePassword").asBoolean()).isFalse();
        assertThat(outcome.body().toString()).doesNotContain("token", "password", ROOT_PASSWORD);

        String token = outcome.token();
        mockMvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.username").value("root"))
                .andExpect(jsonPath("$.data.role").value("ROOT"))
                .andExpect(jsonPath("$.data.tenantCode").value("default"))
                .andExpect(jsonPath("$.data.accessChangeMode").value("SIMPLE"));

        MvcResult logout = mockMvc.perform(post("/api/v1/auth/logout")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(20000))
                .andReturn();
        assertThat(logout.getResponse().getHeaders("Set-Cookie"))
                .anyMatch(header -> header.startsWith("mcp_console_jwt=;")
                        && header.contains("Max-Age=0") && header.contains("HttpOnly"));

        // Stateless JWT: logout clears the cookie but does not blacklist the token.
        mockMvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());

        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_operation_log WHERE action = 'AUTH_LOGIN' AND result = 'SUCCESS'",
                Integer.class)).isEqualTo(1);
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_operation_log WHERE action = 'AUTH_LOGOUT' AND result = 'SUCCESS'",
                Integer.class)).isEqualTo(1);
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_operation_log WHERE " + detailExpr() + " LIKE ?",
                Integer.class, "%" + ROOT_PASSWORD + "%")).isZero();
    }

    @Test
    void accountLocksAfterFiveFailuresAndRecoversAfterFifteenMinutes() throws Exception {
        // Unknown tenant and wrong password are indistinguishable (40100).
        mockMvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(loginBody("nope", "root", "WrongPass123")))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(40100));

        for (int attempt = 1; attempt <= 4; attempt++) {
            mockMvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                            .content(loginBody("default", "root", "WrongPass123")))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value(40100));
        }
        mockMvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(loginBody("default", "root", "WrongPass123")))
                .andExpect(status().isLocked())
                .andExpect(jsonPath("$.code").value(42301));
        mockMvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(loginBody("default", "root", ROOT_PASSWORD)))
                .andExpect(status().isLocked())
                .andExpect(jsonPath("$.code").value(42301));

        long rootId = rootUserId();
        assertThat(jdbc().queryForObject(
                "SELECT failed_attempts FROM mcp_user WHERE id = ?", Integer.class, rootId)).isEqualTo(5);
        assertThat(jdbc().queryForObject(
                "SELECT locked_until FROM mcp_user WHERE id = ?", Timestamp.class, rootId)).isNotNull();
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_operation_log WHERE action = 'AUTH_LOGIN' AND result = 'FAIL'"
                        + " AND error_code = '42301'", Integer.class)).isGreaterThanOrEqualTo(1);
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_operation_log WHERE " + detailExpr() + " LIKE ?",
                Integer.class, "%" + ROOT_PASSWORD + "%")).isZero();

        // Simulate the 15-minute lock window ending.
        jdbc().update("UPDATE mcp_user SET locked_until = ? WHERE id = ?",
                Timestamp.from(Instant.now().minusSeconds(60)), rootId);
        LoginOutcome success = login("default", ROOT_USERNAME, ROOT_PASSWORD);
        assertThat(success.token()).isNotBlank();
        assertThat(jdbc().queryForObject(
                "SELECT failed_attempts FROM mcp_user WHERE id = ?", Integer.class, rootId)).isZero();
        assertThat(jdbc().queryForObject(
                "SELECT locked_until FROM mcp_user WHERE id = ?", Timestamp.class, rootId)).isNull();
    }

    @Test
    void missingTamperedExpiredAndForeignJwtAreRejectedWithoutFallback() throws Exception {
        mockMvc.perform(get("/api/v1/auth/me"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(40100))
                .andExpect(jsonPath("$.data").value(org.hamcrest.Matchers.nullValue()));

        mockMvc.perform(get("/api/v1/auth/me").cookie(new Cookie("mcp_console_jwt", "not-a-jwt")))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(40100));

        String token = loginToken("default", ROOT_USERNAME, ROOT_PASSWORD);
        // Change a fully significant base64url character inside the signature.
        int position = token.lastIndexOf('.') + 5;
        char original = token.charAt(position);
        String tampered = token.substring(0, position) + (original == 'A' ? 'B' : 'A')
                + token.substring(position + 1);
        mockMvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer " + tampered))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(40100));

        String expired = jwtService.issue(rootUserId(), 1L, "ROOT", -1);
        mockMvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer " + expired))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(40100));

        String unknownUser = jwtService.issue(987654321L, 1L, "ROOT", 60);
        mockMvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer " + unknownUser))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(40100));

        String foreignTenant = jwtService.issue(rootUserId(), 2L, "ROOT", 60);
        mockMvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer " + foreignTenant))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(40100));

        // The DB role is authoritative: a USER token claiming ROOT stays a USER.
        String rootToken = loginToken("default", ROOT_USERNAME, ROOT_PASSWORD);
        Map<String, Object> user = new LinkedHashMap<>();
        user.put("username", "carol");
        user.put("displayName", "Carol");
        user.put("role", "USER");
        user.put("password", "CarolPass123");
        MvcResult created = mockMvc.perform(post("/api/v1/users")
                        .header("Authorization", "Bearer " + rootToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(user)))
                .andExpect(status().isOk()).andReturn();
        long carolId = Long.parseLong(body(created).get("data").get("id").asString());
        clearMustChange(carolId, 1L);
        String carolToken = loginToken("default", "carol", "CarolPass123");
        String forgedRole = jwtService.issue(carolId, 1L, "ROOT", 60);
        mockMvc.perform(get("/api/v1/users").header("Authorization", "Bearer " + forgedRole))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(40300));
        assertThat(carolToken).isNotBlank();
    }

    @Test
    void mustChangePasswordWhitelistAndSelfServiceChangePassword() throws Exception {
        String rootToken = loginToken("default", ROOT_USERNAME, ROOT_PASSWORD);
        Map<String, Object> user = new LinkedHashMap<>();
        user.put("username", "alice");
        user.put("displayName", "Alice");
        user.put("role", "USER");
        user.put("password", "AlicePass123");
        mockMvc.perform(post("/api/v1/users")
                        .header("Authorization", "Bearer " + rootToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(user)))
                .andExpect(status().isOk());

        LoginOutcome outcome = login("default", "alice", "AlicePass123");
        assertThat(outcome.body().get("data").get("mustChangePassword").asBoolean()).isTrue();
        String cookie = outcome.token();
        Cookie jwtCookie = new Cookie("mcp_console_jwt", cookie);

        mockMvc.perform(get("/api/v1/services").cookie(jwtCookie))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40003));
        mockMvc.perform(get("/api/v1/auth/me").cookie(jwtCookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.mustChangePassword").value(true));

        mockMvc.perform(post("/api/v1/auth/change-password").cookie(jwtCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"oldPassword\":\"WrongOld123\",\"newPassword\":\"BrandNew123\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.data.errors[0].field").value("oldPassword"));
        mockMvc.perform(post("/api/v1/auth/change-password").cookie(jwtCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"oldPassword\":\"AlicePass123\",\"newPassword\":\"short\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.data.errors[0].field").value("newPassword"));
        mockMvc.perform(post("/api/v1/auth/change-password").cookie(jwtCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"oldPassword\":\"AlicePass123\",\"newPassword\":\"AlicePass123\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.data.errors[0].field").value("newPassword"));
        mockMvc.perform(post("/api/v1/auth/change-password").cookie(jwtCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"oldPassword\":\"AlicePass123\",\"newPassword\":\"Alice123456\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.data.errors[0].field").value("newPassword"));

        MvcResult changed = mockMvc.perform(post("/api/v1/auth/change-password").cookie(jwtCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"oldPassword\":\"AlicePass123\",\"newPassword\":\"BrandNew123\"}"))
                .andExpect(status().isOk())
                .andReturn();
        String newToken = cookieToken(changed);
        assertThat(newToken).isNotBlank().isNotEqualTo(cookie);
        mockMvc.perform(get("/api/v1/auth/me")
                        .header("Authorization", "Bearer " + newToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.mustChangePassword").value(false));
        mockMvc.perform(get("/api/v1/services")
                        .header("Authorization", "Bearer " + newToken))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(loginBody("default", "alice", "AlicePass123")))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(40100));
        assertThat(loginToken("default", "alice", "BrandNew123")).isNotBlank();
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_operation_log WHERE action = 'AUTH_CHANGE_PASSWORD'",
                Integer.class)).isEqualTo(1);
        assertThat(jdbc().queryForObject(
                "SELECT COUNT(*) FROM mcp_operation_log WHERE " + detailExpr() + " LIKE ?",
                Integer.class, "%BrandNew123%")).isZero();
    }

    @Test
    void csrfRejectsCrossOriginCookieWritesButAllowsSameOriginAndBearer() throws Exception {
        String token = loginToken("default", ROOT_USERNAME, ROOT_PASSWORD);
        Cookie cookie = new Cookie("mcp_console_jwt", token);
        String tagBody = "{\"name\":\"CSRF\",\"color\":\"#1677FF\"}";

        mockMvc.perform(post("/api/v1/tags").cookie(cookie)
                        .header("Host", "localhost:8080")
                        .header("Origin", "http://evil.test")
                        .contentType(MediaType.APPLICATION_JSON).content(tagBody))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(40300));

        mockMvc.perform(post("/api/v1/tags").cookie(cookie)
                        .header("Host", "localhost:8080")
                        .header("Referer", "http://evil.test/page")
                        .contentType(MediaType.APPLICATION_JSON).content(tagBody))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(40300));

        // Safe methods are not CSRF-checked.
        mockMvc.perform(get("/api/v1/services").cookie(cookie)
                        .header("Host", "localhost:8080")
                        .header("Origin", "http://evil.test"))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/tags").cookie(cookie)
                        .header("Host", "localhost:8080")
                        .header("Origin", "http://localhost:8080")
                        .contentType(MediaType.APPLICATION_JSON).content(tagBody))
                .andExpect(status().isOk());

        // Bearer authentication bypasses the cookie CSRF check.
        mockMvc.perform(post("/api/v1/tags")
                        .header("Authorization", "Bearer " + token)
                        .header("Host", "localhost:8080")
                        .header("Origin", "http://evil.test")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"BearerCSRF\",\"color\":\"#1677FF\"}"))
                .andExpect(status().isOk());
    }

    @Test
    void consoleJwtTtlAndAccessChangeModeAreReadFromEffectiveConfig() throws Exception {
        jdbc().update("INSERT INTO mcp_config (id, scope, tenant_id, config_key, value, value_type,"
                + " created_at, updated_at, version) VALUES (?, 'TENANT', 1, ?, ?, 'INT',"
                + " CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 0)",
                990001L, "auth.console_jwt_ttl_minutes", "60");
        jdbc().update("INSERT INTO mcp_config (id, scope, tenant_id, config_key, value, value_type,"
                + " created_at, updated_at, version) VALUES (?, 'TENANT', 1, ?, ?, 'ENUM',"
                + " CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 0)",
                990002L, "access.change_mode", "APPROVAL");
        configService.invalidate(1L);

        LoginOutcome outcome = login("default", ROOT_USERNAME, ROOT_PASSWORD);
        String setCookie = outcome.response().getHeaders("Set-Cookie").stream()
                .filter(header -> header.startsWith("mcp_console_jwt="))
                .findFirst().orElseThrow();
        assertThat(setCookie).contains("Max-Age=3600");
        mockMvc.perform(get("/api/v1/auth/me")
                        .header("Authorization", "Bearer " + outcome.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.accessChangeMode").value("APPROVAL"));
    }

    private static String loginBody(String tenantCode, String username, String password) {
        return "{\"tenantCode\":\"" + tenantCode + "\",\"username\":\"" + username
                + "\",\"password\":\"" + password + "\"}";
    }
}
