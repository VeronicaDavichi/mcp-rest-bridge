package com.veronicadavichi.mcprestbridge.modules.apifox.controller;

import com.veronicadavichi.mcprestbridge.auth.AuthContext;
import com.veronicadavichi.mcprestbridge.auth.PermissionService;
import com.veronicadavichi.mcprestbridge.auth.PermissionService.Action;
import com.veronicadavichi.mcprestbridge.auth.PermissionService.Target;
import com.veronicadavichi.mcprestbridge.common.ApiResponse;
import com.veronicadavichi.mcprestbridge.modules.apifox.dto.ApifoxModuleView;
import com.veronicadavichi.mcprestbridge.modules.apifox.dto.ApifoxProjectView;
import com.veronicadavichi.mcprestbridge.modules.apifox.service.ApifoxService;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Read-only project/module discovery for the Apifox import source. */
@RestController
@RequestMapping("/api/v1/apifox")
public class ApifoxController {

    private final ApifoxService apifoxService;
    private final PermissionService permissionService;

    public ApifoxController(ApifoxService apifoxService, PermissionService permissionService) {
        this.apifoxService = apifoxService;
        this.permissionService = permissionService;
    }

    @GetMapping("/projects")
    public ApiResponse<List<ApifoxProjectView>> projects(
            @RequestHeader(value = ApifoxService.ACCESS_TOKEN_HEADER, required = false) String accessToken) {
        requireWrite();
        return ApiResponse.success(apifoxService.listProjects(accessToken));
    }

    @GetMapping("/projects/{projectId}/modules")
    public ApiResponse<List<ApifoxModuleView>> modules(
            @PathVariable String projectId,
            @RequestParam(required = false) String branchId,
            @RequestHeader(value = ApifoxService.ACCESS_TOKEN_HEADER, required = false) String accessToken) {
        requireWrite();
        return ApiResponse.success(apifoxService.listModules(projectId, branchId, accessToken));
    }

    private void requireWrite() {
        var actor = AuthContext.require();
        permissionService.require(actor, Action.RESOURCE_WRITE, new Target(actor.tenantId()));
    }
}
