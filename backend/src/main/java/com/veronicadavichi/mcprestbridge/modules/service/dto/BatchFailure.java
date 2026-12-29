package com.veronicadavichi.mcprestbridge.modules.service.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record BatchFailure(String id, int code, String message, Integer currentVersion) {
}
