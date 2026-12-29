package com.veronicadavichi.mcprestbridge.modules.apifox.service;

import com.veronicadavichi.mcprestbridge.common.BizException;
import com.veronicadavichi.mcprestbridge.common.ErrorCode;
import com.veronicadavichi.mcprestbridge.common.ValidationError;
import com.veronicadavichi.mcprestbridge.common.ValidationErrors;
import com.veronicadavichi.mcprestbridge.config.StartupGuard;
import com.veronicadavichi.mcprestbridge.modules.apifox.client.ApifoxApiClient;
import com.veronicadavichi.mcprestbridge.modules.apifox.client.ApifoxApiException;
import com.veronicadavichi.mcprestbridge.modules.apifox.dto.ApifoxModuleView;
import com.veronicadavichi.mcprestbridge.modules.apifox.dto.ApifoxProjectView;
import java.util.List;
import org.springframework.stereotype.Service;

/**
 * Token resolution and user-facing error mapping for the read-only Apifox
 * import source. Upstream response bodies and access tokens never leave this
 * layer in an exception or log line.
 */
@Service
public class ApifoxService {

    public static final String ACCESS_TOKEN_HEADER = "X-Apifox-Access-Token";
    private static final long MB = 1024L * 1024L;

    private final ApifoxApiClient client;
    private final StartupGuard startupGuard;

    public ApifoxService(ApifoxApiClient client, StartupGuard startupGuard) {
        this.client = client;
        this.startupGuard = startupGuard;
    }

    public record ApifoxExport(byte[] bytes, long projectId, long moduleId, Long branchId) {
    }

    public List<ApifoxProjectView> listProjects(String requestToken) {
        String token = resolveToken(requestToken);
        try {
            return client.listProjects(token);
        } catch (ApifoxApiException ex) {
            throw translate(ex, "accessToken", "request", "request");
        }
    }

    public List<ApifoxModuleView> listModules(
            String projectIdRaw, String branchIdRaw, String requestToken) {
        long projectId = requireId("projectId", projectIdRaw);
        Long branchId = optionalId("branchId", branchIdRaw);
        String token = resolveToken(requestToken);
        try {
            return client.listModules(projectId, branchId, token);
        } catch (ApifoxApiException ex) {
            throw translate(ex, "projectId", "projectId", "projectId");
        }
    }

    public ApifoxExport exportModule(
            String projectIdRaw,
            String moduleIdRaw,
            String branchIdRaw,
            String requestToken,
            int maxFileMb) {
        long projectId = requireId("projectId", projectIdRaw);
        long moduleId = requireId("moduleId", moduleIdRaw);
        Long branchId = optionalId("branchId", branchIdRaw);
        String token = resolveToken(requestToken);
        try {
            byte[] bytes = client.exportModule(
                    projectId, moduleId, branchId, token, maxFileMb * MB);
            return new ApifoxExport(bytes, projectId, moduleId, branchId);
        } catch (ApifoxApiException ex) {
            if (ex.kind() == ApifoxApiException.Kind.RESPONSE_TOO_LARGE) {
                throw validation("moduleId", "Apifox 导出内容超过 " + maxFileMb + "MB");
            }
            throw translate(ex, "projectId", "moduleId", "moduleId");
        }
    }

    private String resolveToken(String requestToken) {
        String token;
        if (requestToken != null && !requestToken.isBlank()) {
            token = requestToken.trim();
        } else {
            token = startupGuard.properties().apifoxAccessToken();
            token = token == null ? null : token.trim();
        }
        if (token == null || token.isEmpty()) {
            throw validation("accessToken", "缺少 Apifox 访问令牌");
        }
        if (token.length() > 4096
                || token.chars().anyMatch(
                        c -> Character.isWhitespace(c) || Character.isISOControl(c))) {
            throw validation("accessToken", "Apifox 访问令牌格式非法");
        }
        return token;
    }

    private static BizException translate(
            ApifoxApiException ex, String forbiddenField, String notFoundField, String badRequestField) {
        return switch (ex.kind()) {
            case UNAUTHORIZED -> validation("accessToken", "Apifox 访问令牌无效或已过期");
            case FORBIDDEN -> validation(
                    forbiddenField,
                    "projectId".equals(forbiddenField)
                            ? "Apifox 项目不存在或无权访问"
                            : "Apifox 访问令牌无权访问该资源");
            case NOT_FOUND -> validation(
                    notFoundField,
                    switch (notFoundField) {
                        case "moduleId" -> "Apifox 模块不存在或无权访问";
                        case "projectId" -> "Apifox 项目不存在或无权访问";
                        default -> "Apifox 请求的资源不存在";
                    });
            case BAD_REQUEST -> validation(badRequestField, "Apifox 请求参数无效");
            case RATE_LIMITED -> upstream("Apifox 请求过于频繁，请稍后重试");
            case UPSTREAM_ERROR -> upstream("Apifox 服务暂时不可用，请稍后重试");
            case TIMEOUT -> upstream("Apifox 请求超时，请稍后重试");
            case NETWORK -> upstream("无法连接 Apifox 服务，请检查网络或服务地址");
            case REDIRECT -> upstream("Apifox 返回了重定向响应，已拒绝跟随");
            case INVALID_RESPONSE -> upstream("Apifox 响应格式无效");
            case RESPONSE_TOO_LARGE -> upstream("Apifox 响应内容过大");
        };
    }

    private static BizException upstream(String message) {
        return new BizException(ErrorCode.UPSTREAM_UNAVAILABLE, message);
    }

    private static long requireId(String field, String raw) {
        if (raw == null || raw.isBlank()) {
            throw validation(field, field + " 不能为空");
        }
        try {
            long id = Long.parseLong(raw.trim());
            if (id > 0) {
                return id;
            }
        } catch (NumberFormatException ignored) {
            // fall through to the validation error below
        }
        throw validation(field, field + " 非法");
    }

    private static Long optionalId(String field, String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return requireId(field, raw);
    }

    private static BizException validation(String field, String message) {
        return new BizException(
                ErrorCode.VALIDATION_ERROR,
                message,
                ValidationErrors.data(List.of(new ValidationError(field, message))));
    }
}
