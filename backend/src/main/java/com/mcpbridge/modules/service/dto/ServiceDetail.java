package com.mcpbridge.modules.service.dto;

import com.mcpbridge.modules.tag.dto.TagRef;
import java.time.Instant;
import java.util.List;

public record ServiceDetail(
        Long id,
        String name,
        String shortName,
        String urlPrefix,
        String description,
        boolean enabled,
        List<TagRef> tags,
        List<ServiceAuthParamView> authParams,
        int version,
        Instant createdAt,
        Instant updatedAt) {
}
