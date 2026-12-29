package com.veronicadavichi.mcprestbridge.modules.access.dto;

import java.util.List;

public record ApiKeyScopeView(String scopeMode, List<String> serviceIds) {
}
