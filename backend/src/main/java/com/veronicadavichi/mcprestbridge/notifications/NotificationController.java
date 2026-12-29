package com.veronicadavichi.mcprestbridge.notifications;

import com.veronicadavichi.mcprestbridge.auth.AuthContext;
import com.veronicadavichi.mcprestbridge.common.ApiResponse;
import com.veronicadavichi.mcprestbridge.common.BizException;
import com.veronicadavichi.mcprestbridge.common.ErrorCode;
import com.veronicadavichi.mcprestbridge.common.PageParams;
import com.veronicadavichi.mcprestbridge.common.PageResult;
import com.veronicadavichi.mcprestbridge.notifications.dto.NotificationDismissAllResult;
import com.veronicadavichi.mcprestbridge.notifications.dto.NotificationDismissResult;
import com.veronicadavichi.mcprestbridge.notifications.dto.NotificationReadResult;
import com.veronicadavichi.mcprestbridge.notifications.dto.NotificationView;
import com.veronicadavichi.mcprestbridge.notifications.dto.UnreadCountResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/notifications")
public class NotificationController {

    private final NotificationService notificationService;

    public NotificationController(NotificationService notificationService) {
        this.notificationService = notificationService;
    }

    @GetMapping
    public ApiResponse<PageResult<NotificationView>> list(
            @RequestParam(required = false) Boolean includeDismissed,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer pageSize) {
        return ApiResponse.success(notificationService.list(
                Boolean.TRUE.equals(includeDismissed), PageParams.of(page, pageSize),
                AuthContext.require()));
    }

    @GetMapping("/unread-count")
    public ApiResponse<UnreadCountResponse> unreadCount() {
        return ApiResponse.success(notificationService.unreadCount(AuthContext.require()));
    }

    @PatchMapping("/{id}/read")
    public ApiResponse<NotificationReadResult> read(@PathVariable String id) {
        return ApiResponse.success(notificationService.markRead(
                notificationId(id), AuthContext.require()));
    }

    @PatchMapping("/{id}/dismiss")
    public ApiResponse<NotificationDismissResult> dismiss(@PathVariable String id) {
        return ApiResponse.success(notificationService.dismiss(
                notificationId(id), AuthContext.require()));
    }

    @PostMapping("/dismiss-all")
    public ApiResponse<NotificationDismissAllResult> dismissAll() {
        return ApiResponse.success(notificationService.dismissAll(AuthContext.require()));
    }

    private static long notificationId(String raw) {
        try {
            long id = Long.parseLong(raw);
            if (id > 0) {
                return id;
            }
        } catch (NumberFormatException ignored) {
            // fall through to 40401
        }
        throw new BizException(ErrorCode.NOT_FOUND, "通知不存在");
    }
}
