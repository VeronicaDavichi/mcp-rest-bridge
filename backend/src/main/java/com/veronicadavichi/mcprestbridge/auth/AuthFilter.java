package com.veronicadavichi.mcprestbridge.auth;

import com.veronicadavichi.mcprestbridge.auth.AuthContext.Principal;
import com.veronicadavichi.mcprestbridge.auth.JwtService.Claims;
import com.veronicadavichi.mcprestbridge.auth.UserStatusCache.UserStatus;
import com.veronicadavichi.mcprestbridge.common.ApiResponse;
import com.veronicadavichi.mcprestbridge.common.ErrorCode;
import com.veronicadavichi.mcprestbridge.common.TraceIdFilter;
import com.veronicadavichi.mcprestbridge.config.JacksonConfig;
import com.veronicadavichi.mcprestbridge.config.StartupGuard;
import com.veronicadavichi.mcprestbridge.infra.context.TenantContext;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.json.JsonMapper;

/**
 * Single authentication entry for the management API and the MCP transports
 * (U6/M4). In {@code dev} mode every request gets the fixed ROOT principal; in
 * {@code jwt} mode management APIs accept only the console JWT (cookie first,
 * then Bearer) while MCP endpoints accept only an api-key. There is never a
 * fallback to the default tenant.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class AuthFilter extends OncePerRequestFilter {

    public static final String COOKIE_NAME = "mcp_console_jwt";
    private static final JsonMapper JSON = JacksonConfig.mapperForTests();
    private static final Set<String> SAFE_METHODS = Set.of("GET", "HEAD", "OPTIONS", "TRACE");
    private static final String DEV_TENANT_CODE = "default";

    private final StartupGuard startupGuard;
    private final JwtService jwtService;
    private final UserStatusCache userStatusCache;
    private final ApiKeyAuthenticator apiKeyAuthenticator;
    private final AgentAuthService agentAuthService;
    private final Clock clock;

    public AuthFilter(
            StartupGuard startupGuard,
            JwtService jwtService,
            UserStatusCache userStatusCache,
            ApiKeyAuthenticator apiKeyAuthenticator,
            AgentAuthService agentAuthService,
            Clock clock) {
        this.startupGuard = startupGuard;
        this.jwtService = jwtService;
        this.userStatusCache = userStatusCache;
        this.apiKeyAuthenticator = apiKeyAuthenticator;
        this.agentAuthService = agentAuthService;
        this.clock = clock;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        try {
            String requestPath = pathOf(request);
            if ("/admin/mcp".equals(requestPath) && !"POST".equalsIgnoreCase(request.getMethod())) {
                response.setHeader("Allow", "POST");
                response.setStatus(HttpServletResponse.SC_METHOD_NOT_ALLOWED);
                return;
            }
            if ("/mcp".equals(pathOf(request)) && "OPTIONS".equalsIgnoreCase(request.getMethod())) {
                // Spring MVC answers OPTIONS automatically before the controller;
                // the MCP endpoint contract requires 405 for every non-POST verb.
                response.setHeader("Allow", "POST");
                response.setStatus(HttpServletResponse.SC_METHOD_NOT_ALLOWED);
                return;
            }
            if ("dev".equals(startupGuard.properties().authMode())) {
                TenantContext.setTenantId(1L);
                AuthContext.set(new Principal(
                        0L, "dev", "dev", "ROOT", 1L, DEV_TENANT_CODE, "DEV", null, null, false));
                filterChain.doFilter(request, response);
                return;
            }
            String path = requestPath;
            if (isMcpPath(path)) {
                if ("/admin/mcp".equals(path)) {
                    handleAdminMcp(request, response, filterChain);
                } else {
                    handleMcp(request, response, filterChain);
                }
                return;
            }
            if (path.equals("/api/v1") || path.startsWith("/api/v1/")) {
                handleManagementApi(request, response, filterChain, path);
                return;
            }
            filterChain.doFilter(request, response);
        } finally {
            TenantContext.clear();
            AuthContext.clear();
        }
    }

    private void handleManagementApi(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain,
            String path)
            throws ServletException, IOException {
        if (path.equals("/api/v1/auth/login")) {
            filterChain.doFilter(request, response);
            return;
        }
        if (path.equals("/api/v1/auth/logout")) {
            Authenticated logoutAuth = authenticateJwt(request);
            if (logoutAuth != null) {
                if (logoutAuth.viaCookie() && !SAFE_METHODS.contains(request.getMethod())
                        && crossOrigin(request)) {
                    writeApiError(response, ErrorCode.FORBIDDEN, "无权限");
                    return;
                }
                install(logoutAuth.principal());
            }
            filterChain.doFilter(request, response);
            return;
        }
        Authenticated auth = authenticateJwt(request);
        if (auth == null) {
            writeApiError(response, ErrorCode.UNAUTHORIZED, "未认证");
            return;
        }
        if (auth.viaCookie() && !SAFE_METHODS.contains(request.getMethod()) && crossOrigin(request)) {
            writeApiError(response, ErrorCode.FORBIDDEN, "无权限");
            return;
        }
        if (auth.principal().mustChangePassword() && !mustChangeWhitelisted(request, path)) {
            writeApiError(response, ErrorCode.STATE_NOT_ALLOWED, "请先修改密码");
            return;
        }
        install(auth.principal());
        filterChain.doFilter(request, response);
    }

    private void handleMcp(
            HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        if (crossOrigin(request)) {
            writeMcpError(response, 403, -32003, "Forbidden");
            return;
        }
        String header = request.getHeader("Authorization");
        String token = null;
        if (header != null && header.regionMatches(true, 0, "Bearer ", 0, 7)) {
            token = header.substring(7).trim();
        }
        if (token == null || token.isBlank()) {
            writeMcpError(response, 401, -32001, "Unauthorized");
            return;
        }
        Principal principal;
        try {
            principal = apiKeyAuthenticator.authenticate(token, clientIp(request));
        } catch (RuntimeException ex) {
            writeMcpError(response, 401, -32001, "Unauthorized");
            return;
        }
        install(principal);
        filterChain.doFilter(request, response);
    }

    /**
     * 011 admin MCP: the only accepted credential is an {@code agt_} agent
     * token (no JWT cookie, no data-plane api-key). Non-POST verbs are 405.
     */
    private void handleAdminMcp(
            HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        if (!"POST".equalsIgnoreCase(request.getMethod())) {
            response.setHeader("Allow", "POST");
            response.setStatus(HttpServletResponse.SC_METHOD_NOT_ALLOWED);
            return;
        }
        if (crossOrigin(request)) {
            writeMcpError(response, 403, -32003, "Forbidden");
            return;
        }
        String header = request.getHeader("Authorization");
        String token = null;
        if (header != null && header.regionMatches(true, 0, "Bearer ", 0, 7)) {
            token = header.substring(7).trim();
        }
        if (token == null || token.isBlank()) {
            writeMcpError(response, 401, -32001, "Unauthorized");
            return;
        }
        Principal principal;
        try {
            principal = agentAuthService.authenticate(token, clientIp(request));
        } catch (RuntimeException ex) {
            writeMcpError(response, 401, -32001, "Unauthorized");
            return;
        }
        install(principal);
        filterChain.doFilter(request, response);
    }

    private Authenticated authenticateJwt(HttpServletRequest request) {
        String token = null;
        boolean viaCookie = false;
        Cookie[] cookies = request.getCookies();
        if (cookies != null) {
            for (Cookie cookie : cookies) {
                if (COOKIE_NAME.equals(cookie.getName())
                        && cookie.getValue() != null && !cookie.getValue().isBlank()) {
                    token = cookie.getValue();
                    viaCookie = true;
                    break;
                }
            }
        }
        if (token == null) {
            String header = request.getHeader("Authorization");
            if (header != null && header.regionMatches(true, 0, "Bearer ", 0, 7)) {
                token = header.substring(7).trim();
                viaCookie = false;
            }
        }
        if (token == null || token.isBlank()) {
            return null;
        }
        Claims claims = jwtService.verify(token);
        if (claims == null) {
            return null;
        }
        UserStatus status = userStatusCache.get(claims.userId());
        if (status == null || !status.isUsable(Instant.now(clock))) {
            return null;
        }
        if (status.tenantId() != claims.tenantId()) {
            return null;
        }
        // The database role is authoritative; the role claim is only advisory.
        Principal principal = new Principal(
                status.userId(),
                status.username(),
                status.displayName(),
                status.role(),
                status.tenantId(),
                status.tenantCode(),
                "CONSOLE",
                null,
                null,
                status.mustChangePassword());
        return new Authenticated(principal, viaCookie);
    }

    private static boolean mustChangeWhitelisted(HttpServletRequest request, String path) {
        String method = request.getMethod();
        return ("GET".equals(method) && "/api/v1/auth/me".equals(path))
                || ("POST".equals(method) && "/api/v1/auth/change-password".equals(path))
                || ("POST".equals(method) && "/api/v1/auth/logout".equals(path));
    }

    private static void install(Principal principal) {
        TenantContext.setTenantId(principal.tenantId());
        AuthContext.set(principal);
    }

    private static String pathOf(HttpServletRequest request) {
        String uri = request.getRequestURI();
        String contextPath = request.getContextPath();
        if (contextPath != null && !contextPath.isEmpty() && uri.startsWith(contextPath)) {
            uri = uri.substring(contextPath.length());
        }
        return uri;
    }

    private static boolean isMcpPath(String path) {
        return path.equals("/mcp") || path.endsWith("/mcp")
                || path.equals("/sse") || path.endsWith("/sse")
                || path.equals("/messages") || path.endsWith("/messages");
    }

    /**
     * True when Origin (preferred) or Referer is present and its authority does
     * not match the Host header. Missing Origin and Referer are allowed.
     */
    private static boolean crossOrigin(HttpServletRequest request) {
        String origin = request.getHeader("Origin");
        String host = request.getHeader("Host");
        if (host == null || host.isBlank()) {
            host = request.getServerName() + (request.getServerPort() > 0
                    ? ":" + request.getServerPort() : "");
        }
        if (origin != null && !origin.isBlank()) {
            if ("null".equalsIgnoreCase(origin.trim())) {
                return true;
            }
            try {
                String authority = URI.create(origin.trim()).getAuthority();
                return authority == null || !authority.equalsIgnoreCase(host);
            } catch (IllegalArgumentException ex) {
                return true;
            }
        }
        String referer = request.getHeader("Referer");
        if (referer != null && !referer.isBlank()) {
            try {
                String authority = URI.create(referer.trim()).getAuthority();
                return authority == null || !authority.equalsIgnoreCase(host);
            } catch (IllegalArgumentException ex) {
                return true;
            }
        }
        return false;
    }

    private static String clientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            int comma = forwarded.indexOf(',');
            return (comma >= 0 ? forwarded.substring(0, comma) : forwarded).trim();
        }
        return request.getRemoteAddr();
    }

    private static void writeApiError(HttpServletResponse response, ErrorCode code, String message)
            throws IOException {
        response.setStatus(code.httpStatus().value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write(JSON.writeValueAsString(ApiResponse.of(code, message, null)));
    }

    private static void writeMcpError(HttpServletResponse response, int httpStatus, int rpcCode, String message)
            throws IOException {
        response.setStatus(httpStatus);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("code", rpcCode);
        error.put("message", message);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("jsonrpc", "2.0");
        body.put("id", null);
        body.put("error", error);
        response.getWriter().write(JSON.writeValueAsString(body));
    }

    private record Authenticated(Principal principal, boolean viaCookie) {
    }
}
