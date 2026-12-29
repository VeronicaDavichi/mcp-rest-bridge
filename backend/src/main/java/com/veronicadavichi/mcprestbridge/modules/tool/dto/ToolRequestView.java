package com.veronicadavichi.mcprestbridge.modules.tool.dto;

import java.util.List;

public record ToolRequestView(
        List<ParamView> pathParams,
        List<ParamView> headers,
        List<ParamView> cookies,
        List<ParamView> queryParams,
        RequestBodyView requestBody) {
}
