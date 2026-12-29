package com.veronicadavichi.mcprestbridge.modules.change.controller;

import com.veronicadavichi.mcprestbridge.auth.AuthContext;
import com.veronicadavichi.mcprestbridge.common.ApiResponse;
import com.veronicadavichi.mcprestbridge.common.BizException;
import com.veronicadavichi.mcprestbridge.common.ErrorCode;
import com.veronicadavichi.mcprestbridge.common.PageParams;
import com.veronicadavichi.mcprestbridge.common.PageResult;
import com.veronicadavichi.mcprestbridge.modules.change.dto.ChangeRequestApproveResponse;
import com.veronicadavichi.mcprestbridge.modules.change.dto.ChangeRequestCommentRequest;
import com.veronicadavichi.mcprestbridge.modules.change.dto.ChangeRequestDetail;
import com.veronicadavichi.mcprestbridge.modules.change.dto.ChangeRequestStatusResponse;
import com.veronicadavichi.mcprestbridge.modules.change.dto.ChangeRequestSubmitRequest;
import com.veronicadavichi.mcprestbridge.modules.change.dto.ChangeRequestSubmitResponse;
import com.veronicadavichi.mcprestbridge.modules.change.dto.ChangeRequestSummary;
import com.veronicadavichi.mcprestbridge.modules.change.service.ChangeRequestService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/change-requests")
public class ChangeRequestController {

    private final ChangeRequestService changeRequestService;

    public ChangeRequestController(ChangeRequestService changeRequestService) {
        this.changeRequestService = changeRequestService;
    }

    @PostMapping
    public ApiResponse<ChangeRequestSubmitResponse> submit(
            @RequestBody ChangeRequestSubmitRequest request) {
        return ApiResponse.success(changeRequestService.submit(request, AuthContext.require()));
    }

    @GetMapping
    public ApiResponse<PageResult<ChangeRequestSummary>> list(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String targetType,
            @RequestParam(required = false) String action,
            @RequestParam(required = false) String requesterId,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer pageSize) {
        return ApiResponse.success(changeRequestService.list(
                status, targetType, action, requesterId,
                PageParams.of(page, pageSize), AuthContext.require()));
    }

    @GetMapping("/mine")
    public ApiResponse<PageResult<ChangeRequestSummary>> mine(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer pageSize) {
        return ApiResponse.success(changeRequestService.mine(
                status, PageParams.of(page, pageSize), AuthContext.require()));
    }

    @GetMapping("/{requestId}")
    public ApiResponse<ChangeRequestDetail> detail(@PathVariable String requestId) {
        return ApiResponse.success(changeRequestService.detail(
                requestId(requestId), AuthContext.require()));
    }

    @PostMapping("/{requestId}/approve")
    public ApiResponse<ChangeRequestApproveResponse> approve(
            @PathVariable String requestId,
            @RequestBody(required = false) ChangeRequestCommentRequest request) {
        return ApiResponse.success(changeRequestService.approve(
                requestId(requestId), request == null ? null : request.comment(), AuthContext.require()));
    }

    @PostMapping("/{requestId}/reject")
    public ApiResponse<ChangeRequestStatusResponse> reject(
            @PathVariable String requestId,
            @RequestBody(required = false) ChangeRequestCommentRequest request) {
        return ApiResponse.success(changeRequestService.reject(
                requestId(requestId), request == null ? null : request.comment(), AuthContext.require()));
    }

    @PostMapping("/{requestId}/withdraw")
    public ApiResponse<ChangeRequestStatusResponse> withdraw(@PathVariable String requestId) {
        return ApiResponse.success(changeRequestService.withdraw(
                requestId(requestId), AuthContext.require()));
    }

    private static long requestId(String raw) {
        try {
            long id = Long.parseLong(raw.trim());
            if (id > 0) {
                return id;
            }
        } catch (RuntimeException ignored) {
            // fall through
        }
        throw new BizException(ErrorCode.NOT_FOUND, "申请不存在");
    }
}
