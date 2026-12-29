package com.veronicadavichi.mcprestbridge.modules.apifox.client;

import com.veronicadavichi.mcprestbridge.config.JacksonConfig;
import com.veronicadavichi.mcprestbridge.config.StartupGuard;
import com.veronicadavichi.mcprestbridge.modules.apifox.client.ApifoxApiException.Kind;
import com.veronicadavichi.mcprestbridge.modules.apifox.dto.ApifoxModuleView;
import com.veronicadavichi.mcprestbridge.modules.apifox.dto.ApifoxProjectView;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Read-only Apifox Open API client used by the import source.
 *
 * <p>The base URL comes exclusively from validated server configuration. The
 * access token is supplied per call, sent only in the outbound Authorization
 * header, and never echoed or logged. Redirects are refused, the whole call is
 * time-bounded and response bodies are read with a hard byte cap.
 */
@Component
public class ApifoxApiClient {

    static final String API_VERSION = "2026-05-28";
    static final String USER_AGENT = "mcp-rest-bridge/0.1.0";
    static final long LIST_RESPONSE_LIMIT = 2L * 1024L * 1024L;
    private static final MediaType JSON_MEDIA_TYPE = MediaType.get("application/json");
    private static final JsonMapper JSON = JacksonConfig.mapperForTests();

    private final String baseUrl;
    private final OkHttpClient httpClient;

    @Autowired
    public ApifoxApiClient(StartupGuard startupGuard) {
        this(startupGuard.properties().apifoxApiBaseUrl(), startupGuard.properties().apifoxTimeoutMs());
    }

    ApifoxApiClient(String baseUrl, int timeoutMs) {
        this.baseUrl = baseUrl;
        this.httpClient = new OkHttpClient.Builder()
                .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .writeTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .callTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .followRedirects(false)
                .followSslRedirects(false)
                .build();
    }

    public List<ApifoxProjectView> listProjects(String accessToken) {
        Request request = baseRequest("/api/v1/user-projects", accessToken, null, null)
                .get()
                .build();
        byte[] bytes = execute(request, LIST_RESPONSE_LIMIT);
        return parseProjects(readEnvelopeData(bytes));
    }

    public List<ApifoxModuleView> listModules(long projectId, Long branchId, String accessToken) {
        Request request = baseRequest(
                        "/api/v1/projects/" + projectId + "/modules", accessToken, projectId, branchId)
                .get()
                .build();
        byte[] bytes = execute(request, LIST_RESPONSE_LIMIT);
        return parseModules(readEnvelopeData(bytes));
    }

    public byte[] exportModule(
            long projectId, long moduleId, Long branchId, String accessToken, long maxBytes) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("scope", Map.of("type", "ALL"));
        body.put("moduleId", moduleId);
        body.put("oasVersion", "3.0");
        String payload;
        try {
            payload = JSON.writeValueAsString(body);
        } catch (RuntimeException ex) {
            throw new IllegalStateException("Unable to serialize Apifox export request", ex);
        }
        Request request = baseRequest(
                        "/api/v1/projects/" + projectId + "/export-openapi", accessToken, projectId, branchId)
                .post(RequestBody.create(payload, JSON_MEDIA_TYPE))
                .build();
        return execute(request, maxBytes);
    }

    private Request.Builder baseRequest(
            String path, String accessToken, Long projectId, Long branchId) {
        Request.Builder builder = new Request.Builder()
                .url(baseUrl + path)
                .header("Authorization", "Bearer " + accessToken)
                .header("Accept", "application/json")
                .header("X-Apifox-Api-Version", API_VERSION)
                .header("User-Agent", USER_AGENT);
        if (projectId != null) {
            builder.header("X-Project-Id", Long.toString(projectId));
        }
        if (branchId != null) {
            builder.header("X-Branch-Id", Long.toString(branchId));
        }
        return builder;
    }

    private byte[] execute(Request request, long maxBytes) {
        try (Response response = httpClient.newCall(request).execute()) {
            checkStatus(response.code());
            ResponseBody body = response.body();
            return readLimited(body == null ? null : body.byteStream(), maxBytes);
        } catch (ApifoxApiException ex) {
            throw ex;
        } catch (InterruptedIOException ex) {
            throw new ApifoxApiException(Kind.TIMEOUT, 0, ex);
        } catch (IOException ex) {
            throw new ApifoxApiException(Kind.NETWORK, 0, ex);
        }
    }

    private static void checkStatus(int status) {
        if (status >= 200 && status < 300) {
            return;
        }
        Kind kind;
        if (status >= 300 && status < 400) {
            kind = Kind.REDIRECT;
        } else if (status == 401) {
            kind = Kind.UNAUTHORIZED;
        } else if (status == 403) {
            kind = Kind.FORBIDDEN;
        } else if (status == 404) {
            kind = Kind.NOT_FOUND;
        } else if (status == 400 || status == 422) {
            kind = Kind.BAD_REQUEST;
        } else if (status == 429) {
            kind = Kind.RATE_LIMITED;
        } else {
            kind = Kind.UPSTREAM_ERROR;
        }
        throw new ApifoxApiException(kind, status);
    }

    private static byte[] readLimited(InputStream stream, long maxBytes) throws IOException {
        if (stream == null) {
            return new byte[0];
        }
        try (InputStream in = stream) {
            ByteArrayOutputStream out = new ByteArrayOutputStream(
                    (int) Math.min(Math.max(maxBytes, 0), 64L * 1024L));
            byte[] buffer = new byte[8192];
            long total = 0;
            int read;
            while ((read = in.read(buffer)) >= 0) {
                if (read == 0) {
                    continue;
                }
                total += read;
                if (total > maxBytes) {
                    throw new ApifoxApiException(Kind.RESPONSE_TOO_LARGE, 0);
                }
                out.write(buffer, 0, read);
            }
            return out.toByteArray();
        }
    }

    private static JsonNode readEnvelopeData(byte[] bytes) {
        try {
            JsonNode root = JSON.readTree(bytes);
            if (root == null || !root.isObject() || !root.path("success").asBoolean(false)) {
                throw new ApifoxApiException(Kind.UPSTREAM_ERROR, 200);
            }
            return root.path("data");
        } catch (ApifoxApiException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            throw new ApifoxApiException(Kind.INVALID_RESPONSE, 200, ex);
        }
    }

    private static List<ApifoxProjectView> parseProjects(JsonNode data) {
        if (!data.isArray()) {
            throw new ApifoxApiException(Kind.INVALID_RESPONSE, 200);
        }
        List<ApifoxProjectView> projects = new ArrayList<>();
        for (JsonNode item : data) {
            long id = requiredId(item);
            projects.add(new ApifoxProjectView(
                    id,
                    text(item, "name"),
                    optionalLong(item, "teamId"),
                    text(item, "description"),
                    text(item, "type")));
        }
        return List.copyOf(projects);
    }

    private static List<ApifoxModuleView> parseModules(JsonNode data) {
        if (!data.isArray()) {
            throw new ApifoxApiException(Kind.INVALID_RESPONSE, 200);
        }
        List<ApifoxModuleView> modules = new ArrayList<>();
        for (JsonNode item : data) {
            long id = requiredId(item);
            modules.add(new ApifoxModuleView(
                    id,
                    text(item, "name"),
                    text(item, "description"),
                    text(item, "type")));
        }
        return List.copyOf(modules);
    }

    private static long requiredId(JsonNode item) {
        if (item == null || !item.isObject()) {
            throw new ApifoxApiException(Kind.INVALID_RESPONSE, 200);
        }
        JsonNode id = item.path("id");
        if (!id.isNumber()) {
            throw new ApifoxApiException(Kind.INVALID_RESPONSE, 200);
        }
        long value = id.asLong();
        if (value <= 0) {
            throw new ApifoxApiException(Kind.INVALID_RESPONSE, 200);
        }
        return value;
    }

    private static Long optionalLong(JsonNode item, String field) {
        JsonNode value = item.path(field);
        return value.isNumber() ? value.asLong() : null;
    }

    private static String text(JsonNode item, String field) {
        JsonNode value = item.path(field);
        return value.isString() ? value.asString() : "";
    }
}
