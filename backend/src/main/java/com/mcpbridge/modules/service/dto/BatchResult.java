package com.mcpbridge.modules.service.dto;

import java.util.List;

public record BatchResult(List<String> successIds, List<BatchFailure> failed) {
}
