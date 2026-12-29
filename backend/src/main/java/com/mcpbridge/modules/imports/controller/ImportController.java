package com.mcpbridge.modules.imports.controller;

import com.mcpbridge.auth.AuthContext;
import com.mcpbridge.auth.PermissionService;
import com.mcpbridge.auth.PermissionService.Action;
import com.mcpbridge.auth.PermissionService.Target;
import com.mcpbridge.common.ApiResponse;
import com.mcpbridge.common.BizException;
import com.mcpbridge.common.ErrorCode;
import com.mcpbridge.modules.imports.dto.ImportCommitRequest;
import com.mcpbridge.modules.imports.dto.ImportCommitResponse;
import com.mcpbridge.modules.imports.dto.ImportUploadResponse;
import com.mcpbridge.modules.imports.service.ImportService;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1/services/{serviceId}/imports")
public class ImportController {

    private final ImportService importService;
    private final PermissionService permissionService;

    public ImportController(ImportService importService, PermissionService permissionService) {
        this.importService = importService;
        this.permissionService = permissionService;
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<ImportUploadResponse> upload(
            @PathVariable String serviceId,
            @RequestParam(value = "file", required = false) MultipartFile file) {
        requireWrite();
        return ApiResponse.success(importService.upload(
                serviceId(serviceId), file, AuthContext.require()));
    }

    @PostMapping("/{importId}/commit")
    public ApiResponse<ImportCommitResponse> commit(
            @PathVariable String serviceId,
            @PathVariable String importId,
            @RequestBody(required = false) ImportCommitRequest request) {
        requireWrite();
        return ApiResponse.success(importService.commit(
                serviceId(serviceId), importId(importId), request, AuthContext.require()));
    }

    @DeleteMapping("/{importId}")
    public ApiResponse<Void> cancel(
            @PathVariable String serviceId, @PathVariable String importId) {
        requireWrite();
        importService.cancel(serviceId(serviceId), importId(importId));
        return ApiResponse.success(null);
    }

    private static long serviceId(String raw) {
        try {
            long id = Long.parseLong(raw);
            if (id > 0) {
                return id;
            }
        } catch (NumberFormatException ignored) {
            // fall through to 40401
        }
        throw new BizException(ErrorCode.NOT_FOUND, "服务不存在");
    }

    private static long importId(String raw) {
        try {
            long id = Long.parseLong(raw);
            if (id > 0) {
                return id;
            }
        } catch (NumberFormatException ignored) {
            // fall through to 40401
        }
        throw new BizException(ErrorCode.NOT_FOUND, "导入会话不存在");
    }

    private void requireWrite() {
        var actor = AuthContext.require();
        permissionService.require(actor, Action.RESOURCE_WRITE, new Target(actor.tenantId()));
    }
}
