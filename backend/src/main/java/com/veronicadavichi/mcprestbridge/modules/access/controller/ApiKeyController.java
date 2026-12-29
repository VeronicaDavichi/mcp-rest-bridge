package com.veronicadavichi.mcprestbridge.modules.access.controller;

import com.veronicadavichi.mcprestbridge.auth.AuthContext;
import com.veronicadavichi.mcprestbridge.common.ApiResponse;
import com.veronicadavichi.mcprestbridge.common.BizException;
import com.veronicadavichi.mcprestbridge.common.ErrorCode;
import com.veronicadavichi.mcprestbridge.common.PageParams;
import com.veronicadavichi.mcprestbridge.common.PageResult;
import com.veronicadavichi.mcprestbridge.modules.access.dto.ApiKeyCreateRequest;
import com.veronicadavichi.mcprestbridge.modules.access.dto.ApiKeyCreatedResponse;
import com.veronicadavichi.mcprestbridge.modules.access.dto.ApiKeyScopeRequest;
import com.veronicadavichi.mcprestbridge.modules.access.dto.ApiKeyScopeView;
import com.veronicadavichi.mcprestbridge.modules.access.dto.ApiKeyStatusRequest;
import com.veronicadavichi.mcprestbridge.modules.access.dto.ApiKeyStatusResult;
import com.veronicadavichi.mcprestbridge.modules.access.dto.ApiKeyView;
import com.veronicadavichi.mcprestbridge.modules.access.service.ApiKeyService;
import org.springframework.web.bind.annotation.DeleteMapping;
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
@RequestMapping("/api/v1/access/api-keys")
public class ApiKeyController {

    private final ApiKeyService apiKeyService;

    public ApiKeyController(ApiKeyService apiKeyService) {
        this.apiKeyService = apiKeyService;
    }

    @GetMapping
    public ApiResponse<PageResult<ApiKeyView>> list(
            @RequestParam(required = false) String scope,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer pageSize) {
        return ApiResponse.success(apiKeyService.list(
                scope, status, PageParams.of(page, pageSize), AuthContext.require()));
    }

    @PostMapping
    public ApiResponse<ApiKeyCreatedResponse> create(@RequestBody ApiKeyCreateRequest request) {
        return ApiResponse.success(apiKeyService.create(request, AuthContext.require()));
    }

    @PatchMapping("/{id}/status")
    public ApiResponse<ApiKeyStatusResult> status(
            @PathVariable String id, @RequestBody ApiKeyStatusRequest request) {
        return ApiResponse.success(apiKeyService.setStatus(
                keyId(id), request == null ? null : request.getStatus(), AuthContext.require()));
    }

    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(@PathVariable String id) {
        apiKeyService.delete(keyId(id), AuthContext.require());
        return ApiResponse.success(null);
    }

    @PutMapping("/{id}/services")
    public ApiResponse<ApiKeyScopeView> services(
            @PathVariable String id, @RequestBody ApiKeyScopeRequest request) {
        return ApiResponse.success(apiKeyService.setServices(keyId(id), request, AuthContext.require()));
    }

    private static long keyId(String raw) {
        try {
            long id = Long.parseLong(raw);
            if (id > 0) {
                return id;
            }
        } catch (NumberFormatException ignored) {
            // fall through to 40401
        }
        throw new BizException(ErrorCode.NOT_FOUND, "api-key 不存在");
    }
}
