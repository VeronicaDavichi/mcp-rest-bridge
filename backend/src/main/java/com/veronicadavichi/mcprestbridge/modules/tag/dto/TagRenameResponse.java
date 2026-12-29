package com.veronicadavichi.mcprestbridge.modules.tag.dto;

import java.util.List;

public record TagRenameResponse(
        TagView tag, boolean created, List<String> mergedTagIds, int affectedServiceCount) {
}
