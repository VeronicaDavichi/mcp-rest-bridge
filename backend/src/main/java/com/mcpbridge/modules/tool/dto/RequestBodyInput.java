package com.mcpbridge.modules.tool.dto;

import java.util.List;

public record RequestBodyInput(String type, List<ParamInput> params, String example) {
}
