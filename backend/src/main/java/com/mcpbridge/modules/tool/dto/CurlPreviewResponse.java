package com.mcpbridge.modules.tool.dto;

import java.util.List;

public record CurlPreviewResponse(int seq, String curl, List<CurlWarning> warnings) {
}
