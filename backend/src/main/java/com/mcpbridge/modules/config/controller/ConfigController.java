package com.mcpbridge.modules.config.controller;

import com.mcpbridge.auth.AuthContext;
import com.mcpbridge.auth.PermissionService;
import com.mcpbridge.common.ApiResponse;
import com.mcpbridge.modules.config.dto.ConfigListResponse;
import com.mcpbridge.modules.config.dto.ConfigPutRequest;
import com.mcpbridge.modules.config.service.ConfigAdminService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/configs")
public class ConfigController {

    private final ConfigAdminService configAdminService;
    private final PermissionService permissionService;

    public ConfigController(ConfigAdminService configAdminService, PermissionService permissionService) {
        this.configAdminService = configAdminService;
        this.permissionService = permissionService;
    }

    @GetMapping
    public ApiResponse<ConfigListResponse> list() {
        var actor = AuthContext.require();
        permissionService.require(actor, PermissionService.Action.CONFIG_READ,
                new PermissionService.Target(actor.tenantId()));
        return ApiResponse.success(configAdminService.list(actor));
    }

    @PutMapping
    public ApiResponse<ConfigListResponse> update(@RequestBody ConfigPutRequest request) {
        var actor = AuthContext.require();
        permissionService.require(actor, PermissionService.Action.CONFIG_WRITE_TENANT,
                new PermissionService.Target(actor.tenantId()));
        return ApiResponse.success(configAdminService.update(request, actor));
    }
}
