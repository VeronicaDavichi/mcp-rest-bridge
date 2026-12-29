package com.veronicadavichi.mcprestbridge.modules.user.controller;

import com.veronicadavichi.mcprestbridge.auth.AuthContext;
import com.veronicadavichi.mcprestbridge.auth.PermissionService;
import com.veronicadavichi.mcprestbridge.auth.PermissionService.Action;
import com.veronicadavichi.mcprestbridge.auth.PermissionService.Target;
import com.veronicadavichi.mcprestbridge.common.ApiResponse;
import com.veronicadavichi.mcprestbridge.common.BizException;
import com.veronicadavichi.mcprestbridge.common.ErrorCode;
import com.veronicadavichi.mcprestbridge.common.PageParams;
import com.veronicadavichi.mcprestbridge.common.PageResult;
import com.veronicadavichi.mcprestbridge.modules.user.dto.PasswordResetRequest;
import com.veronicadavichi.mcprestbridge.modules.user.dto.PasswordResetResponse;
import com.veronicadavichi.mcprestbridge.modules.user.dto.UserCreateRequest;
import com.veronicadavichi.mcprestbridge.modules.user.dto.UserCreateResponse;
import com.veronicadavichi.mcprestbridge.modules.user.dto.UserStatusRequest;
import com.veronicadavichi.mcprestbridge.modules.user.dto.UserStatusResult;
import com.veronicadavichi.mcprestbridge.modules.user.dto.UserUpdateRequest;
import com.veronicadavichi.mcprestbridge.modules.user.dto.UserView;
import com.veronicadavichi.mcprestbridge.modules.user.service.UserService;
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
@RequestMapping("/api/v1/users")
public class UserController {

    private final UserService userService;
    private final PermissionService permissionService;

    public UserController(UserService userService, PermissionService permissionService) {
        this.userService = userService;
        this.permissionService = permissionService;
    }

    @GetMapping
    public ApiResponse<PageResult<UserView>> list(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String role,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer pageSize) {
        require(Action.USER_READ);
        return ApiResponse.success(userService.list(keyword, role, status, PageParams.of(page, pageSize)));
    }

    @PostMapping
    public ApiResponse<UserCreateResponse> create(@RequestBody UserCreateRequest request) {
        require(Action.USER_WRITE);
        return ApiResponse.success(userService.create(request, AuthContext.require()));
    }

    @PutMapping("/{id}")
    public ApiResponse<UserView> update(
            @PathVariable String id, @RequestBody UserUpdateRequest request) {
        long userId = userId(id);
        require(Action.USER_WRITE);
        return ApiResponse.success(userService.update(userId, request, AuthContext.require()));
    }

    @PatchMapping("/{id}/status")
    public ApiResponse<UserStatusResult> status(
            @PathVariable String id, @RequestBody UserStatusRequest request) {
        long userId = userId(id);
        require(Action.USER_WRITE);
        return ApiResponse.success(userService.setStatus(
                userId, request == null ? null : request.getStatus(), AuthContext.require()));
    }

    @PostMapping("/{id}/password/reset")
    public ApiResponse<PasswordResetResponse> resetPassword(
            @PathVariable String id, @RequestBody(required = false) PasswordResetRequest request) {
        long userId = userId(id);
        require(Action.USER_WRITE);
        return ApiResponse.success(userService.resetPassword(userId, request, AuthContext.require()));
    }

    private void require(Action action) {
        var actor = AuthContext.require();
        permissionService.require(actor, action, new Target(actor.tenantId()));
    }

    private static long userId(String raw) {
        try {
            long id = Long.parseLong(raw);
            if (id > 0) {
                return id;
            }
        } catch (NumberFormatException ignored) {
            // fall through to 40401
        }
        throw new BizException(ErrorCode.NOT_FOUND, "用户不存在");
    }
}
