package com.veronicadavichi.mcprestbridge.modules.tool.dto;

import java.util.List;

public record RequestBodyView(String type, List<ParamView> params, String example) {
}
