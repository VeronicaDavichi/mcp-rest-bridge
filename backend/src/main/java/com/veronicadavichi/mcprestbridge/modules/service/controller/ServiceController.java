package com.veronicadavichi.mcprestbridge.modules.service.controller;

import com.veronicadavichi.mcprestbridge.auth.AuthContext;
import com.veronicadavichi.mcprestbridge.auth.AuthContext.Principal;
import com.veronicadavichi.mcprestbridge.auth.PermissionService;
import com.veronicadavichi.mcprestbridge.auth.PermissionService.Action;
import com.veronicadavichi.mcprestbridge.auth.PermissionService.Target;
import com.veronicadavichi.mcprestbridge.common.ApiResponse;
import com.veronicadavichi.mcprestbridge.common.BizException;
import com.veronicadavichi.mcprestbridge.common.ErrorCode;
import com.veronicadavichi.mcprestbridge.common.PageParams;
import com.veronicadavichi.mcprestbridge.common.PageResult;
import com.veronicadavichi.mcprestbridge.modules.service.dto.BatchResult;
import com.veronicadavichi.mcprestbridge.modules.service.dto.ServiceBatchDeleteRequest;
import com.veronicadavichi.mcprestbridge.modules.service.dto.ServiceBatchTagsRequest;
import com.veronicadavichi.mcprestbridge.modules.service.dto.ServiceDetail;
import com.veronicadavichi.mcprestbridge.modules.service.dto.ServiceIdsRequest;
import com.veronicadavichi.mcprestbridge.modules.service.dto.ServiceInput;
import com.veronicadavichi.mcprestbridge.modules.service.dto.ServiceListItem;
import com.veronicadavichi.mcprestbridge.modules.service.dto.ServiceOption;
import com.veronicadavichi.mcprestbridge.modules.service.dto.ServiceStatusRequest;
import com.veronicadavichi.mcprestbridge.modules.service.dto.ServiceStatusResult;
import com.veronicadavichi.mcprestbridge.modules.service.dto.TestConnectionRequest;
import com.veronicadavichi.mcprestbridge.modules.service.dto.TestConnectionResult;
import com.veronicadavichi.mcprestbridge.modules.service.service.ServiceBatchService;
import com.veronicadavichi.mcprestbridge.modules.service.service.ServiceService;
import com.veronicadavichi.mcprestbridge.modules.service.service.TestConnectionService;
import java.util.List;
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
@RequestMapping("/api/v1/services")
public class ServiceController {

    private final ServiceService serviceService;
    private final ServiceBatchService batchService;
    private final TestConnectionService testConnectionService;
    private final PermissionService permissionService;

    public ServiceController(
            ServiceService serviceService,
            ServiceBatchService batchService,
            TestConnectionService testConnectionService,
            PermissionService permissionService) {
        this.serviceService = serviceService;
        this.batchService = batchService;
        this.testConnectionService = testConnectionService;
        this.permissionService = permissionService;
    }

    @GetMapping
    public ApiResponse<PageResult<ServiceListItem>> list(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String tagIds,
            @RequestParam(required = false) Boolean enabled,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer pageSize) {
        return ApiResponse.success(serviceService.list(
                keyword, tagIds, enabled, PageParams.of(page, pageSize)));
    }

    @GetMapping("/options")
    public ApiResponse<List<ServiceOption>> options() {
        return ApiResponse.success(serviceService.options());
    }

    @PostMapping
    public ApiResponse<ServiceDetail> create(@RequestBody ServiceInput input) {
        requireWrite();
        return ApiResponse.success(serviceService.create(input, actor()));
    }

    @PostMapping("/test-connection")
    public ApiResponse<TestConnectionResult> testConnection(@RequestBody TestConnectionRequest request) {
        requireWrite();
        return ApiResponse.success(testConnectionService.test(request));
    }

    @GetMapping("/{id}")
    public ApiResponse<ServiceDetail> get(@PathVariable String id) {
        return ApiResponse.success(serviceService.get(serviceId(id)));
    }

    @PutMapping("/{id}")
    public ApiResponse<ServiceDetail> update(@PathVariable String id, @RequestBody ServiceInput input) {
        requireWrite();
        return ApiResponse.success(serviceService.update(serviceId(id), input, actor()));
    }

    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(
            @PathVariable String id, @RequestParam(required = false) Integer version) {
        requireWrite();
        serviceService.delete(serviceId(id), version, actor());
        return ApiResponse.success(null);
    }

    @PatchMapping("/{id}/status")
    public ApiResponse<ServiceStatusResult> status(
            @PathVariable String id, @RequestBody ServiceStatusRequest request) {
        requireWrite();
        return ApiResponse.success(serviceService.setStatus(
                serviceId(id), request == null ? null : request.enabled(), actor()));
    }

    @PostMapping("/batch/enable")
    public ApiResponse<BatchResult> batchEnable(@RequestBody ServiceIdsRequest request) {
        requireWrite();
        return batchResponse(batchService.setEnabled(request, true, actor()));
    }

    @PostMapping("/batch/disable")
    public ApiResponse<BatchResult> batchDisable(@RequestBody ServiceIdsRequest request) {
        requireWrite();
        return batchResponse(batchService.setEnabled(request, false, actor()));
    }

    @PostMapping("/batch/delete")
    public ApiResponse<BatchResult> batchDelete(@RequestBody ServiceBatchDeleteRequest request) {
        requireWrite();
        return batchResponse(batchService.delete(request, actor()));
    }

    @PostMapping("/batch/tags")
    public ApiResponse<BatchResult> batchTags(@RequestBody ServiceBatchTagsRequest request) {
        requireWrite();
        return batchResponse(batchService.tags(request, actor()));
    }

    private static ApiResponse<BatchResult> batchResponse(BatchResult result) {
        return result.failed().isEmpty() ? ApiResponse.success(result) : ApiResponse.partial(result);
    }

    private static Principal actor() {
        return AuthContext.require();
    }

    private void requireWrite() {
        Principal actor = AuthContext.require();
        permissionService.require(actor, Action.RESOURCE_WRITE, new Target(actor.tenantId()));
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
}
