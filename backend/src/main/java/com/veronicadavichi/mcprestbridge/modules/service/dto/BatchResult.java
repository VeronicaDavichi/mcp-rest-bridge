package com.veronicadavichi.mcprestbridge.modules.service.dto;

import java.util.List;

public record BatchResult(List<String> successIds, List<BatchFailure> failed) {
}
