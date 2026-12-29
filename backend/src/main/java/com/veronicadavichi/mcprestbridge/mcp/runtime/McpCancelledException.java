package com.veronicadavichi.mcprestbridge.mcp.runtime;

/** The client cancelled an in-flight form-1/form-2 tools/call; no response must be sent. */
public class McpCancelledException extends RuntimeException {

    public McpCancelledException() {
        super("Tool call cancelled");
    }
}
