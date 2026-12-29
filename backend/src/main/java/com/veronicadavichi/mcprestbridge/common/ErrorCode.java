package com.veronicadavichi.mcprestbridge.common;

import org.springframework.http.HttpStatus;

/**
 * Management API codes. The first three digits mirror the HTTP status; the
 * exception is 50002 (upstream unavailable) which maps to HTTP 502.
 */
public enum ErrorCode {

    SUCCESS(20000, "OK", 200),
    PARTIAL_SUCCESS(20001, "部分成功", 200),
    VALIDATION_ERROR(40001, "参数校验失败", 400),
    DUPLICATE(40002, "名称已存在", 400),
    STATE_NOT_ALLOWED(40003, "状态不允许", 400),
    UNAUTHORIZED(40100, "未认证", 401),
    FORBIDDEN(40300, "无权限", 403),
    NOT_FOUND(40401, "资源不存在", 404),
    METHOD_NOT_ALLOWED(40500, "请求方法不支持", 405),
    CONFLICT(40901, "数据已变化，请刷新后重试", 409),
    MEDIA_TYPE_NOT_SUPPORTED(41500, "不支持的媒体类型", 415),
    ACCOUNT_LOCKED(42301, "账号已锁定", 423),
    TOO_MANY_REQUESTS(42901, "请求过于频繁", 429),
    INTERNAL_ERROR(50001, "服务器内部错误", 500),
    UPSTREAM_UNAVAILABLE(50002, "上游服务不可用", 502);

    private final int code;
    private final String defaultMessage;
    private final int httpStatus;

    ErrorCode(int code, String defaultMessage, int httpStatus) {
        this.code = code;
        this.defaultMessage = defaultMessage;
        this.httpStatus = httpStatus;
    }

    public int code() {
        return code;
    }

    public String defaultMessage() {
        return defaultMessage;
    }

    public HttpStatus httpStatus() {
        return HttpStatus.valueOf(httpStatus);
    }
}
