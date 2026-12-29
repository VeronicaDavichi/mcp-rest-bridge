package com.veronicadavichi.mcprestbridge.mcp.runtime;

/**
 * Upstream could not be reached (DNS/connect/timeout). Admin {@code tool.test}
 * maps it to 50002; data-plane calls still render it as an isError result.
 */
public class UpstreamUnavailableException extends ToolCallException {

    public UpstreamUnavailableException(String message) {
        super(message);
    }
}
