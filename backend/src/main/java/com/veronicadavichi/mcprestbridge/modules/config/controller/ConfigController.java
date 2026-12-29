package com.veronicadavichi.mcprestbridge.modules.config.controller;

import com.veronicadavichi.mcprestbridge.auth.AuthContext;
import com.veronicadavichi.mcprestbridge.auth.PermissionService;
import com.veronicadavichi.mcprestbridge.common.ApiResponse;
import com.veronicadavichi.mcprestbridge.modules.config.dto.ConfigListResponse;
import com.veronicadavichi.mcprestbridge.modules.config.dto.ConfigPutRequest;
import com.veronicadavichi.mcprestbridge.modules.config.service.ConfigAdminService;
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
