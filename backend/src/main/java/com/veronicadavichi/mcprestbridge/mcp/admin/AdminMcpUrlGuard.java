package com.veronicadavichi.mcprestbridge.mcp.admin;

import com.veronicadavichi.mcprestbridge.artifacts.security.SsrfGuard;
import com.veronicadavichi.mcprestbridge.config.StartupGuard;
import org.springframework.stereotype.Component;

/**
 * SSRF policy for admin-MCP outbound checks (same A3 policy as artifacts):
 * http/https, resolvable host, all addresses public, port in the allow-list.
 */
@Component
public class AdminMcpUrlGuard {

    private final SsrfGuard guard;
    private static volatile SsrfGuard testOverride;

    public AdminMcpUrlGuard(StartupGuard startupGuard) {
        this.guard = SsrfGuard.production(startupGuard.properties().ssrfAllowedPorts());
    }

    /**
     * Test seam: integration tests install a loopback-only policy and clear it
     * afterwards. Production wiring always uses the strict SsrfGuard above.
     */
    public static void useTestGuard(SsrfGuard guard) {
        testOverride = guard;
    }

    public static void clearTestGuard() {
        testOverride = null;
    }

    public SsrfGuard guard() {
        SsrfGuard override = testOverride;
        return override != null ? override : guard;
    }
}
