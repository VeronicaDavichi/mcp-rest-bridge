package com.veronicadavichi.mcprestbridge.modules.tool.controller;

import com.veronicadavichi.mcprestbridge.auth.AuthContext;
import com.veronicadavichi.mcprestbridge.auth.PermissionService;
import com.veronicadavichi.mcprestbridge.auth.PermissionService.Action;
import com.veronicadavichi.mcprestbridge.auth.PermissionService.Target;
import com.veronicadavichi.mcprestbridge.common.ApiResponse;
import com.veronicadavichi.mcprestbridge.common.BizException;
import com.veronicadavichi.mcprestbridge.common.ErrorCode;
import com.veronicadavichi.mcprestbridge.common.PageParams;
import com.veronicadavichi.mcprestbridge.common.PageResult;
import com.veronicadavichi.mcprestbridge.modules.service.dto.BatchResult;
import com.veronicadavichi.mcprestbridge.modules.tool.dto.CurlPreviewRequest;
import com.veronicadavichi.mcprestbridge.modules.tool.dto.CurlPreviewResponse;
import com.veronicadavichi.mcprestbridge.modules.tool.dto.ToolBatchDeleteRequest;
import com.veronicadavichi.mcprestbridge.modules.tool.dto.ToolBatchExportRequest;
import com.veronicadavichi.mcprestbridge.modules.tool.dto.ToolDetail;
import com.veronicadavichi.mcprestbridge.modules.tool.dto.ToolInput;
import com.veronicadavichi.mcprestbridge.modules.tool.dto.ToolListItem;
import com.veronicadavichi.mcprestbridge.modules.tool.dto.ToolStatusRequest;
import com.veronicadavichi.mcprestbridge.modules.tool.dto.ToolStatusResult;
import com.veronicadavichi.mcprestbridge.modules.tool.service.CurlPreviewService;
import com.veronicadavichi.mcprestbridge.modules.tool.service.ToolBatchService;
import com.veronicadavichi.mcprestbridge.modules.tool.service.ToolExportService;
import com.veronicadavichi.mcprestbridge.modules.tool.service.ToolService;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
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
@RequestMapping("/api/v1/tools")
public class ToolController {

    private final ToolService toolService;
    private final ToolBatchService batchService;
    private final ToolExportService exportService;
    private final CurlPreviewService curlPreviewService;
    private final PermissionService permissionService;

    public ToolController(
            ToolService toolService,
            ToolBatchService batchService,
            ToolExportService exportService,
            CurlPreviewService curlPreviewService,
            PermissionService permissionService) {
        this.toolService = toolService;
        this.batchService = batchService;
        this.exportService = exportService;
        this.curlPreviewService = curlPreviewService;
        this.permissionService = permissionService;
    }

    @GetMapping
    public ApiResponse<PageResult<ToolListItem>> list(
            @RequestParam(required = false) String name,
            @RequestParam(required = false) String httpMethod,
            @RequestParam(required = false) String serviceId,
            @RequestParam(required = false) String path,
            @RequestParam(required = false) Boolean enabled,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer pageSize) {
        return ApiResponse.success(toolService.list(
                name, httpMethod, serviceId, path, enabled, PageParams.of(page, pageSize)));
    }

    @PostMapping
    public ApiResponse<ToolDetail> create(@RequestBody ToolInput input) {
        requireWrite();
        return ApiResponse.success(toolService.create(input, AuthContext.require()));
    }

    @PostMapping("/curl-preview")
    public ApiResponse<CurlPreviewResponse> curlPreview(@RequestBody CurlPreviewRequest request) {
        return ApiResponse.success(curlPreviewService.preview(request));
    }

    @PostMapping("/batch/delete")
    public ApiResponse<BatchResult> batchDelete(@RequestBody ToolBatchDeleteRequest request) {
        requireWrite();
        BatchResult result = batchService.delete(request, AuthContext.require());
        return result.failed().isEmpty() ? ApiResponse.success(result) : ApiResponse.partial(result);
    }

    @PostMapping(value = "/batch/export", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<byte[]> batchExport(
            @RequestBody(required = false) ToolBatchExportRequest request) {
        ToolExportService.ExportFile file = exportService.export(request);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + file.filename() + "\"")
                .contentType(MediaType.parseMediaType("application/json; charset=utf-8"))
                .body(file.content());
    }

    @GetMapping("/{id}")
    public ApiResponse<ToolDetail> get(@PathVariable String id) {
        return ApiResponse.success(toolService.get(toolId(id)));
    }

    @PutMapping("/{id}")
    public ApiResponse<ToolDetail> update(@PathVariable String id, @RequestBody ToolInput input) {
        requireWrite();
        return ApiResponse.success(toolService.update(toolId(id), input, AuthContext.require()));
    }

    @PatchMapping("/{id}/status")
    public ApiResponse<ToolStatusResult> status(
            @PathVariable String id, @RequestBody ToolStatusRequest request) {
        requireWrite();
        return ApiResponse.success(toolService.setStatus(
                toolId(id), request == null ? null : request.enabled(), AuthContext.require()));
    }

    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(
            @PathVariable String id, @RequestParam(required = false) Integer version) {
        requireWrite();
        toolService.delete(toolId(id), version, AuthContext.require());
        return ApiResponse.success(null);
    }

    private static long toolId(String raw) {
        try {
            long id = Long.parseLong(raw);
            if (id > 0) {
                return id;
            }
        } catch (NumberFormatException ignored) {
            // fall through to 40401
        }
        throw new BizException(ErrorCode.NOT_FOUND, "工具不存在");
    }

    private void requireWrite() {
        var actor = AuthContext.require();
        permissionService.require(actor, Action.RESOURCE_WRITE, new Target(actor.tenantId()));
    }
}
