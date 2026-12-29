package com.veronicadavichi.mcprestbridge.auth;

import com.veronicadavichi.mcprestbridge.auth.AuthContext.Principal;
import com.veronicadavichi.mcprestbridge.common.BizException;
import com.veronicadavichi.mcprestbridge.common.ErrorCode;
import java.util.Set;
import org.springframework.stereotype.Service;

/**
 * The single authorization entry point (U10). Controllers and services never
 * compare roles directly; they call {@link #require} with an action.
 */
@Service
public class PermissionService {

    public enum Action {
        TENANT_MANAGE,
        USER_READ,
        USER_WRITE,
        RESOURCE_WRITE,
        APIKEY_TENANT_READ,
        APIKEY_MANAGE_OTHER,
        CONFIG_READ,
        CONFIG_WRITE_TENANT,
        CONFIG_WRITE_GLOBAL,
        CHANGE_REQUEST_SUBMIT,
        CHANGE_REQUEST_REVIEW,
        AGENT_TOKEN_MANAGE
    }

    /** Target of an authorization decision; every target carries its tenant. */
    public record Target(long tenantId) {
        public Target {
            if (tenantId <= 0) {
                throw new IllegalArgumentException("tenantId must be positive");
            }
        }
    }

    private static final Set<String> READ_USERS = Set.of("ROOT", "SUPER_ADMIN", "ADMIN");
    private static final Set<String> WRITE_USERS = Set.of("ROOT", "SUPER_ADMIN");
    private static final Set<String> WRITE_RESOURCES = Set.of("ROOT", "SUPER_ADMIN", "ADMIN");
    private static final Set<String> CONFIG_READERS = Set.of("ROOT", "SUPER_ADMIN");
    private static final Set<String> CHANGE_REVIEWERS = Set.of("ROOT", "SUPER_ADMIN", "ADMIN");
    private static final Set<String> CHANGE_SUBMITTERS = Set.of("ROOT", "SUPER_ADMIN", "ADMIN", "USER");

    public boolean can(Principal actor, Action action, Target target) {
        if (actor == null || target == null) {
            return false;
        }
        String role = actor.role();
        return switch (action) {
            case TENANT_MANAGE -> "ROOT".equals(role);
            case USER_READ -> READ_USERS.contains(role);
            case USER_WRITE -> WRITE_USERS.contains(role);
            case RESOURCE_WRITE -> WRITE_RESOURCES.contains(role);
            case APIKEY_TENANT_READ, APIKEY_MANAGE_OTHER -> READ_USERS.contains(role);
            case CONFIG_READ, CONFIG_WRITE_TENANT -> CONFIG_READERS.contains(role);
            case CONFIG_WRITE_GLOBAL -> "ROOT".equals(role);
            case CHANGE_REQUEST_SUBMIT -> CHANGE_SUBMITTERS.contains(role);
            case CHANGE_REQUEST_REVIEW -> CHANGE_REVIEWERS.contains(role);
            case AGENT_TOKEN_MANAGE -> CHANGE_REVIEWERS.contains(role);
        };
    }

    public void require(Principal actor, Action action, Target target) {
        if (!can(actor, action, target)) {
            throw new BizException(ErrorCode.FORBIDDEN, "无权限");
        }
    }
}
