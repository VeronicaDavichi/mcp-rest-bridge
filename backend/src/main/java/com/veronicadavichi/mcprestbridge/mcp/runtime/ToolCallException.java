package com.veronicadavichi.mcprestbridge.mcp.runtime;

/** Expected tool-execution failure; converted to a normal {@code isError:true} result. */
public class ToolCallException extends RuntimeException {

    public ToolCallException(String message) {
        super(message);
    }
}
