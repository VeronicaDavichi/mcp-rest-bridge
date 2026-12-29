package com.mcpbridge.modules.service.dto;

import java.util.List;

public record TestConnectionRequest(
        String urlPrefix,
        String testPath,
        List<AuthParamInput> authParams,
        String serviceId) {
}
