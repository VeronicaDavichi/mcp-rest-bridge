package com.veronicadavichi.mcprestbridge.modules.access.dto;

import java.util.List;

public class ApiKeyScopeRequest {

    private String scopeMode;
    private List<String> serviceIds;

    public String getScopeMode() {
        return scopeMode;
    }

    public void setScopeMode(String scopeMode) {
        this.scopeMode = scopeMode;
    }

    public List<String> getServiceIds() {
        return serviceIds;
    }

    public void setServiceIds(List<String> serviceIds) {
        this.serviceIds = serviceIds;
    }
}
