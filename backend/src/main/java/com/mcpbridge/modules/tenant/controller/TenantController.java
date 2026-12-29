package com.mcpbridge.modules.tenant.controller;

import com.mcpbridge.auth.AuthContext;
import com.mcpbridge.auth.PermissionService;
import com.mcpbridge.auth.PermissionService.Action;
import com.mcpbridge.auth.PermissionService.Target;
import com.mcpbridge.common.ApiResponse;
import com.mcpbridge.common.PageParams;
import com.mcpbridge.common.PageResult;
import com.mcpbridge.modules.tenant.dto.TenantCreateRequest;
import com.mcpbridge.modules.tenant.dto.TenantCreateResponse;
import com.mcpbridge.modules.tenant.dto.TenantStatusRequest;
import com.mcpbridge.modules.tenant.dto.TenantStatusResult;
import com.mcpbridge.modules.tenant.dto.TenantUpdateRequest;
import com.mcpbridge.modules.tenant.dto.TenantView;
import com.mcpbridge.modules.tenant.service.TenantService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/tenants")
public class TenantController {

    private final TenantService tenantService;
    private final PermissionService permissionService;

    public TenantController(TenantService tenantService, PermissionService permissionService) {
        this.tenantService = tenantService;
        this.permissionService = permissionService;
    }

    @GetMapping
    public ApiResponse<PageResult<TenantView>> list(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer pageSize) {
        require(AuthContext.require().tenantId());
        return ApiResponse.success(tenantService.list(keyword, status, PageParams.of(page, pageSize)));
    }

    @PostMapping
    public ApiResponse<TenantCreateResponse> create(@RequestBody TenantCreateRequest request) {
        require(AuthContext.require().tenantId());
        return ApiResponse.success(tenantService.create(request, AuthContext.require()));
    }

    @PutMapping("/{id}")
    public ApiResponse<TenantView> update(
            @PathVariable String id, @RequestBody TenantUpdateRequest request) {
        long tenantId = tenantId(id);
        require(tenantId);
        return ApiResponse.success(tenantService.update(tenantId, request, AuthContext.require()));
    }

    @PatchMapping("/{id}/status")
    public ApiResponse<TenantStatusResult> status(
            @PathVariable String id, @RequestBody TenantStatusRequest request) {
        long tenantId = tenantId(id);
        require(tenantId);
        return ApiResponse.success(tenantService.setStatus(
                tenantId, request == null ? null : request.getStatus(), AuthContext.require()));
    }

    private void require(long targetTenantId) {
        permissionService.require(AuthContext.require(), Action.TENANT_MANAGE, new Target(targetTenantId));
    }

    private static long tenantId(String raw) {
        try {
            long id = Long.parseLong(raw);
            if (id > 0) {
                return id;
            }
        } catch (NumberFormatException ignored) {
            // fall through to 40401
        }
        throw new com.mcpbridge.common.BizException(
                com.mcpbridge.common.ErrorCode.NOT_FOUND, "租户不存在");
    }
}
