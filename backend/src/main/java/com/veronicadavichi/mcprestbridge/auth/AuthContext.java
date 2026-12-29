package com.veronicadavichi.mcprestbridge.auth;

import com.veronicadavichi.mcprestbridge.common.BizException;
import com.veronicadavichi.mcprestbridge.common.ErrorCode;

/**
 * Request-scoped authenticated actor. The full JWT/API-key authentication is
 * implemented by 009; until then dev mode installs a fixed ROOT principal.
 */
public final class AuthContext {

    /**
     * Authenticated actor. {@code source} is CONSOLE (JWT), MCP (api-key) or DEV.
     * {@code tokenId}/{@code scopeMode} are only set for MCP api-key principals.
     */
    public record Principal(
            long userId,
            String username,
            String displayName,
            String role,
            long tenantId,
            String tenantCode,
            String source,
            Long tokenId,
            String scopeMode,
            boolean mustChangePassword) {

        public Principal {
            if (role == null || role.isBlank()) {
                throw new IllegalArgumentException("role is required");
            }
            if (tenantId <= 0) {
                throw new IllegalArgumentException("tenantId must be positive");
            }
        }

        /** Backwards-compatible console principal (used by earlier specs/tests). */
        public Principal(long userId, String username, String role, long tenantId) {
            this(userId, username, username, role, tenantId, null, "CONSOLE", null, null, false);
        }

        public static Principal dev() {
            return new Principal(0L, "dev", "dev", "ROOT", 1L, "default", "DEV", null, null, false);
        }
    }

    private static final ThreadLocal<Principal> CURRENT = new ThreadLocal<>();

    private AuthContext() {
    }

    public static void set(Principal principal) {
        CURRENT.set(principal);
    }

    public static Principal current() {
        return CURRENT.get();
    }

    public static Principal require() {
        Principal principal = CURRENT.get();
        if (principal == null) {
            throw new BizException(ErrorCode.UNAUTHORIZED, "未认证");
        }
        return principal;
    }

    public static Principal clear() {
        Principal previous = CURRENT.get();
        CURRENT.remove();
        return previous;
    }
}
