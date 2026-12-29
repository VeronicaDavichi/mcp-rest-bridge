package com.veronicadavichi.mcprestbridge.mcp.protocol;

/** Protocol-layer failure carrying the JSON-RPC code and its HTTP status (M17). */
public class McpRpcException extends RuntimeException {

    private final int rpcCode;
    private final int httpStatus;
    private final Object data;

    public McpRpcException(int rpcCode, int httpStatus, String message) {
        this(rpcCode, httpStatus, message, null);
    }

    public McpRpcException(int rpcCode, int httpStatus, String message, Object data) {
        super(message);
        this.rpcCode = rpcCode;
        this.httpStatus = httpStatus;
        this.data = data;
    }

    public int rpcCode() {
        return rpcCode;
    }

    public int httpStatus() {
        return httpStatus;
    }

    public Object data() {
        return data;
    }
}
