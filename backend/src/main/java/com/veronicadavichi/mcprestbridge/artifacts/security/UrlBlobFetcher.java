package com.veronicadavichi.mcprestbridge.artifacts.security;

import com.veronicadavichi.mcprestbridge.common.LogSanitizer;
import com.veronicadavichi.mcprestbridge.common.TraceIdFilter;
import com.veronicadavichi.mcprestbridge.config.StartupGuard;
import com.veronicadavichi.mcprestbridge.infra.service.AuditBatchWriter;
import com.veronicadavichi.mcprestbridge.infra.dto.AuditEvent;
import com.veronicadavichi.mcprestbridge.mcp.runtime.ToolCallException;
import com.veronicadavichi.mcprestbridge.modules.config.service.ConfigService;
import jakarta.servlet.http.HttpServletRequest;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import com.veronicadavichi.mcprestbridge.artifacts.dto.BlobFetchContext;
import com.veronicadavichi.mcprestbridge.artifacts.dto.FetchedBlob;
import com.veronicadavichi.mcprestbridge.artifacts.security.PinnedDns;
import com.veronicadavichi.mcprestbridge.artifacts.security.SsrfException;
import com.veronicadavichi.mcprestbridge.artifacts.security.SsrfGuard;
import com.veronicadavichi.mcprestbridge.artifacts.util.ArtifactFileNames;

/**
 * Downloads model-supplied URLs with the full SSRF policy: protocol/port/
 * hostname checks, one-shot DNS validation pinned into OkHttp, no redirects,
 * 3s connect / 10s total timeout and a streaming byte cap. Every attempt writes
 * one BLOB_FETCH audit row without query string, credentials or content.
 */
@Component
public class UrlBlobFetcher {

    private static final Logger log = LoggerFactory.getLogger(UrlBlobFetcher.class);
    private static final long MB = 1024L * 1024L;
    private static final int MAX_TARGET_NAME = 200;
    private static final int MAX_AUDIT_PATH = 512;
    private static final String USER_AGENT = "mcp-rest-bridge/0.1.0";

    private final SsrfGuard guard;
    private final ConfigService configService;
    private final AuditBatchWriter auditBatchWriter;
    private final Clock clock;
    private final long connectTimeoutMs;
    private final long callTimeoutMs;

    @Autowired
    public UrlBlobFetcher(
            ConfigService configService,
            AuditBatchWriter auditBatchWriter,
            StartupGuard startupGuard,
            Clock clock) {
        this(SsrfGuard.production(startupGuard.properties().ssrfAllowedPorts()),
                configService, auditBatchWriter, clock,
                SsrfGuard.connectTimeoutSeconds() * 1000L, SsrfGuard.callTimeoutSeconds() * 1000L);
    }

    UrlBlobFetcher(
            SsrfGuard guard,
            ConfigService configService,
            AuditBatchWriter auditBatchWriter,
            Clock clock) {
        this(guard, configService, auditBatchWriter, clock,
                SsrfGuard.connectTimeoutSeconds() * 1000L, SsrfGuard.callTimeoutSeconds() * 1000L);
    }

    UrlBlobFetcher(
            SsrfGuard guard,
            ConfigService configService,
            AuditBatchWriter auditBatchWriter,
            Clock clock,
            long connectTimeoutMs,
            long callTimeoutMs) {
        this.guard = guard;
        this.configService = configService;
        this.auditBatchWriter = auditBatchWriter;
        this.clock = clock;
        this.connectTimeoutMs = connectTimeoutMs;
        this.callTimeoutMs = callTimeoutMs;
    }

    public FetchedBlob fetch(String rawUrl, BlobFetchContext context) {
        long started = System.nanoTime();
        String host = null;
        String path = null;
        URI parsed = tryParse(rawUrl);
        if (parsed != null) {
            host = parsed.getHost();
            path = parsed.getRawPath();
        }
        Integer httpStatus = null;
        Long byteCount = null;
        String failureReason = null;
        boolean success = false;
        try {
            SsrfGuard.Target target = guard.validate(rawUrl);
            host = target.host();
            path = target.uri().getRawPath();
            long limit = configService.artifactSizeWarnMb(context.tenantId()) * MB;
            OkHttpClient client = new OkHttpClient.Builder()
                    .dns(new PinnedDns(target.addresses()))
                    .followRedirects(false)
                    .followSslRedirects(false)
                    .connectTimeout(connectTimeoutMs, TimeUnit.MILLISECONDS)
                    .readTimeout(callTimeoutMs, TimeUnit.MILLISECONDS)
                    .writeTimeout(callTimeoutMs, TimeUnit.MILLISECONDS)
                    .callTimeout(callTimeoutMs, TimeUnit.MILLISECONDS)
                    .build();
            Request request = new Request.Builder()
                    .url(target.uri().toString())
                    .get()
                    .header("User-Agent", USER_AGENT)
                    .build();
            try (Response response = client.newCall(request).execute()) {
                httpStatus = response.code();
                if (httpStatus >= 300 && httpStatus < 400) {
                    failureReason = "redirect";
                    throw new ToolCallException("URL 重定向被拒绝");
                }
                if (httpStatus < 200 || httpStatus >= 300) {
                    failureReason = "http_error";
                    throw new ToolCallException("URL 下载失败（HTTP " + httpStatus + "）");
                }
                ResponseBody body = response.body();
                byte[] bytes = readLimited(body == null ? null : body.byteStream(), limit);
                String contentType = response.header("Content-Type");
                String fileName = ArtifactFileNames.sanitizeFileName(
                        ArtifactFileNames.fromContentDisposition(response.header("Content-Disposition")), null);
                byteCount = (long) bytes.length;
                success = true;
                return new FetchedBlob(bytes, ArtifactFileNames.contentType(contentType), fileName, httpStatus);
            }
        } catch (SsrfException ex) {
            failureReason = ex.reason();
            throw new ToolCallException(ex.getMessage());
        } catch (ToolCallException ex) {
            if (failureReason == null) {
                failureReason = ex.getMessage() != null && ex.getMessage().contains("大小上限")
                        ? "too_large" : "rejected";
            }
            throw ex;
        } catch (IOException ex) {
            if (failureReason == null) {
                failureReason = classifyIoFailure(ex);
            }
            throw new ToolCallException(ioMessage(ex));
        } catch (RuntimeException ex) {
            if (failureReason == null) {
                failureReason = "error";
            }
            log.warn("URL download failed unexpectedly: {}", LogSanitizer.sanitize(ex.getClass().getSimpleName()));
            throw new ToolCallException("URL 下载失败");
        } finally {
            submitAudit(context, host, path, httpStatus, byteCount, failureReason, success, started);
        }
    }

    private static byte[] readLimited(InputStream stream, long limit) throws IOException {
        if (stream == null) {
            return new byte[0];
        }
        try (InputStream in = stream) {
            ByteArrayOutputStream out = new ByteArrayOutputStream((int) Math.min(limit, 64 * 1024));
            byte[] buffer = new byte[8192];
            long total = 0;
            int read;
            while ((read = in.read(buffer)) >= 0) {
                if (read == 0) {
                    continue;
                }
                total += read;
                if (total > limit) {
                    throw new ToolCallException("下载内容超过大小上限");
                }
                out.write(buffer, 0, read);
            }
            return out.toByteArray();
        }
    }

    private static String classifyIoFailure(IOException ex) {
        String name = ex.getClass().getName().toLowerCase(Locale.ROOT);
        if (name.contains("timeout") || ex instanceof java.io.InterruptedIOException) {
            return "timeout";
        }
        if (ex instanceof java.net.UnknownHostException) {
            return "dns";
        }
        return "io_error";
    }

    private static String ioMessage(IOException ex) {
        String name = ex.getClass().getName().toLowerCase(Locale.ROOT);
        if (name.contains("timeout") || ex instanceof java.io.InterruptedIOException) {
            return "URL 下载超时";
        }
        if (ex instanceof java.net.UnknownHostException) {
            return "URL 主机无法解析";
        }
        return "URL 下载失败";
    }

    private static URI tryParse(String rawUrl) {
        if (rawUrl == null) {
            return null;
        }
        try {
            return new URI(rawUrl);
        } catch (URISyntaxException ex) {
            return null;
        }
    }

    private void submitAudit(
            BlobFetchContext context,
            String host,
            String path,
            Integer httpStatus,
            Long byteCount,
            String failureReason,
            boolean success,
            long startedNanos) {
        try {
            String safeHost = host == null || host.isBlank() ? null : host;
            String safePath = path == null ? null : path;
            String targetName = null;
            if (safeHost != null || safePath != null) {
                targetName = (safeHost == null ? "" : safeHost) + (safePath == null ? "" : safePath);
                if (targetName.length() > MAX_TARGET_NAME) {
                    targetName = targetName.substring(0, MAX_TARGET_NAME);
                }
            }
            LinkedHashMap<String, Object> detail = new LinkedHashMap<>();
            if (safeHost != null) {
                detail.put("host", safeHost);
            }
            if (safePath != null) {
                detail.put("path", safePath.length() > MAX_AUDIT_PATH ? safePath.substring(0, MAX_AUDIT_PATH) : safePath);
            }
            if (httpStatus != null) {
                detail.put("httpStatus", httpStatus);
            }
            if (byteCount != null) {
                detail.put("bytes", byteCount);
            }
            if (failureReason != null) {
                detail.put("reason", failureReason);
            }
            int durationMs = (int) Math.min(Integer.MAX_VALUE, (System.nanoTime() - startedNanos) / 1_000_000L);
            AuditEvent.Builder builder = AuditEvent.builder(context.tenantId(), "MCP", "BLOB_FETCH")
                    .tokenId(context.tokenId())
                    .serviceId(context.serviceId())
                    .toolId(context.toolId())
                    .targetType("URL")
                    .targetName(targetName)
                    .method("GET")
                    .result(success ? "SUCCESS" : "FAIL")
                    .durationMs(durationMs)
                    .requestId(TraceIdFilter.currentOrCreate())
                    .detail(detail);
            var attributes = RequestContextHolder.getRequestAttributes();
            if (attributes instanceof ServletRequestAttributes servletAttributes) {
                HttpServletRequest request = servletAttributes.getRequest();
                String clientIp = clientIp(request);
                if (clientIp != null) {
                    builder.clientIp(clientIp);
                }
                String userAgent = request.getHeader("User-Agent");
                if (userAgent != null) {
                    builder.userAgent(userAgent.length() > 300 ? userAgent.substring(0, 300) : userAgent);
                }
            }
            auditBatchWriter.submit(builder.build());
        } catch (RuntimeException ex) {
            log.warn("Failed to enqueue BLOB_FETCH audit: {}", LogSanitizer.sanitize(ex.getClass().getSimpleName()));
        }
    }

    private static String clientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            int comma = forwarded.indexOf(',');
            String first = (comma >= 0 ? forwarded.substring(0, comma) : forwarded).trim();
            if (!first.isEmpty()) {
                return first.length() > 45 ? first.substring(0, 45) : first;
            }
        }
        String remote = request.getRemoteAddr();
        return remote == null || remote.isBlank() ? null : remote;
    }
}
