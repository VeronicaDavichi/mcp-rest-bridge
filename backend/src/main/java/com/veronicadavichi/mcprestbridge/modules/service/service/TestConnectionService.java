package com.veronicadavichi.mcprestbridge.modules.service.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.veronicadavichi.mcprestbridge.common.BizException;
import com.veronicadavichi.mcprestbridge.common.ErrorCode;
import com.veronicadavichi.mcprestbridge.common.ValidationError;
import com.veronicadavichi.mcprestbridge.common.ValidationErrors;
import com.veronicadavichi.mcprestbridge.modules.service.dto.TestConnectionError;
import com.veronicadavichi.mcprestbridge.modules.service.dto.TestConnectionRequest;
import com.veronicadavichi.mcprestbridge.modules.service.dto.TestConnectionResult;
import com.veronicadavichi.mcprestbridge.modules.service.entity.ServiceAuthParamEntity;
import com.veronicadavichi.mcprestbridge.modules.service.mapper.ServiceAuthParamMapper;
import com.veronicadavichi.mcprestbridge.modules.service.mapper.ServiceMapper;
import com.veronicadavichi.mcprestbridge.modules.service.service.ServiceValidator.ValidatedTestAuthParam;
import com.veronicadavichi.mcprestbridge.modules.service.service.ServiceValidator.ValidatedTestConnection;
import java.io.IOException;
import java.io.InputStream;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.ProtocolException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.channels.UnresolvedAddressException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.net.ssl.SSLException;
import org.springframework.stereotype.Service;

/**
 * One real GET against the configured upstream. The response body is capped at
 * 4 KiB and never logged. Redirects are not followed.
 */
@Service
public class TestConnectionService {

    private static final int MAX_PREVIEW_BYTES = 4096;
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(3);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(5);
    private static final String[] BODY_LOCATIONS = {"BODY_RAW", "BODY_JSON", "FORM_DATA"};

    private final ServiceValidator validator;
    private final ServiceMapper serviceMapper;
    private final ServiceAuthParamMapper authParamMapper;
    private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(CONNECT_TIMEOUT)
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();

    public TestConnectionService(
            ServiceValidator validator,
            ServiceMapper serviceMapper,
            ServiceAuthParamMapper authParamMapper) {
        this.validator = validator;
        this.serviceMapper = serviceMapper;
        this.authParamMapper = authParamMapper;
    }

    public TestConnectionResult test(TestConnectionRequest request) {
        if (request == null) {
            throw validationErrors(List.of(new ValidationError("body", "请求体不能为空")));
        }
        Map<Long, ServiceAuthParamEntity> existingAuth = new HashMap<>();
        if (request.serviceId() != null && !request.serviceId().isBlank()) {
            Long serviceId = parseId(request.serviceId());
            if (serviceId == null) {
                throw validationErrors(List.of(new ValidationError("serviceId", "serviceId 非法")));
            }
            if (serviceMapper.selectById(serviceId) != null) {
                for (ServiceAuthParamEntity row : authParamMapper.selectList(
                        new QueryWrapper<ServiceAuthParamEntity>().eq("service_id", serviceId))) {
                    existingAuth.put(row.getId(), row);
                }
            }
        }
        ValidatedTestConnection validated = validator.validateTestConnection(request, existingAuth);
        long start = System.nanoTime();
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder()
                    .timeout(REQUEST_TIMEOUT)
                    .GET();
            List<String> query = new ArrayList<>();
            List<String> cookies = new ArrayList<>();
            for (ValidatedTestAuthParam param : validated.authParams()) {
                if (param.value() == null) {
                    continue;
                }
                if (isBodyLocation(param.location())) {
                    continue;
                }
                switch (param.location()) {
                    case "QUERY" -> query.add(encode(param.originName()) + "=" + encode(param.value()));
                    case "HEADER" -> builder.header(param.originName(), param.value());
                    case "COOKIE" -> cookies.add(param.originName() + "=" + param.value());
                    default -> {
                    }
                }
            }
            if (!cookies.isEmpty()) {
                builder.header("Cookie", String.join("; ", cookies));
            }
            String url = validated.urlPrefix() + validated.testPath();
            if (!query.isEmpty()) {
                url += (url.contains("?") ? "&" : "?") + String.join("&", query);
            }
            URI uri = URI.create(url);
            try {
                InetAddress.getAllByName(uri.getHost());
            } catch (UnknownHostException ex) {
                return failure(start, "DNS", "域名解析失败");
            }
            builder.uri(uri);
            HttpResponse<InputStream> response = client.send(builder.build(), HttpResponse.BodyHandlers.ofInputStream());
            String preview = "";
            try (InputStream body = response.body()) {
                byte[] bytes = body.readNBytes(MAX_PREVIEW_BYTES);
                preview = new String(bytes, StandardCharsets.UTF_8);
            } catch (IOException ignored) {
                preview = null;
            }
            return new TestConnectionResult(
                    true, response.statusCode(), elapsedMillis(start), preview, null);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return failure(start, "CONNECT", "请求被中断");
        } catch (RuntimeException ex) {
            return failure(start, "INVALID_RESPONSE", "响应无效");
        } catch (IOException ex) {
            TestConnectionError error = classify(ex);
            return failure(start, error.kind(), error.message());
        }
    }

    private static boolean isBodyLocation(String location) {
        for (String body : BODY_LOCATIONS) {
            if (body.equals(location)) {
                return true;
            }
        }
        return false;
    }

    private static TestConnectionError classify(Throwable error) {
        Throwable current = error;
        while (current != null) {
            if (current instanceof UnknownHostException) {
                return new TestConnectionError("DNS", "域名解析失败");
            }
            if (current instanceof UnresolvedAddressException) {
                return new TestConnectionError("DNS", "域名解析失败");
            }
            if (current instanceof SSLException) {
                return new TestConnectionError("TLS", "TLS 握手失败");
            }
            if (current instanceof HttpTimeoutException) {
                return new TestConnectionError("TIMEOUT", "请求超时");
            }
            if (current instanceof ConnectException) {
                return new TestConnectionError("CONNECT", "连接失败");
            }
            if (current instanceof ProtocolException) {
                return new TestConnectionError("INVALID_RESPONSE", "响应无效");
            }
            current = current.getCause();
        }
        return new TestConnectionError("CONNECT", "连接失败");
    }

    private static TestConnectionResult failure(long start, String kind, String message) {
        return new TestConnectionResult(
                false, null, elapsedMillis(start), null, new TestConnectionError(kind, message));
    }

    private static long elapsedMillis(long startNanos) {
        return Math.max(0L, (System.nanoTime() - startNanos) / 1_000_000L);
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static Long parseId(String raw) {
        try {
            long id = Long.parseLong(raw.trim());
            return id > 0 ? id : null;
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static BizException validationErrors(List<ValidationError> errors) {
        return new BizException(
                ErrorCode.VALIDATION_ERROR,
                ErrorCode.VALIDATION_ERROR.defaultMessage(),
                ValidationErrors.data(errors));
    }
}
