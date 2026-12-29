package com.veronicadavichi.mcprestbridge.modules.tool.dto;

import java.util.List;

public record ToolRequestInput(
        List<ParamInput> pathParams,
        List<ParamInput> headers,
        List<ParamInput> cookies,
        List<ParamInput> queryParams,
        RequestBodyInput requestBody) {
}
