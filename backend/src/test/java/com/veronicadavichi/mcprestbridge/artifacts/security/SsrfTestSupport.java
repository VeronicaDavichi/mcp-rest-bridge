package com.veronicadavichi.mcprestbridge.artifacts.security;

import java.net.InetAddress;
import java.util.List;

/** Test-only factory for the loopback-permitting SSRF policy. */
public final class SsrfTestSupport {

    private SsrfTestSupport() {
    }

    public static SsrfGuard loopback(int port) {
        return SsrfGuard.allowingLoopbackForTests(List.of(port),
                host -> List.of(InetAddress.getByName("127.0.0.1")));
    }
}
