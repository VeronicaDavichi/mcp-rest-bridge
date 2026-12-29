package com.veronicadavichi.mcprestbridge.modules.tool.service;

import com.veronicadavichi.mcprestbridge.common.SensitiveValues;
import com.veronicadavichi.mcprestbridge.config.JacksonConfig;
import com.veronicadavichi.mcprestbridge.modules.tool.dto.BlobConfigInput;
import com.veronicadavichi.mcprestbridge.modules.tool.dto.BlobConfigView;
import com.veronicadavichi.mcprestbridge.modules.tool.dto.ParamInput;
import com.veronicadavichi.mcprestbridge.modules.tool.dto.ParamView;
import com.veronicadavichi.mcprestbridge.modules.tool.dto.RequestBodyInput;
import com.veronicadavichi.mcprestbridge.modules.tool.dto.RequestBodyView;
import com.veronicadavichi.mcprestbridge.modules.tool.dto.ResponseSpecInput;
import com.veronicadavichi.mcprestbridge.modules.tool.dto.ResponseSpecView;
import com.veronicadavichi.mcprestbridge.modules.tool.dto.ToolRequestInput;
import com.veronicadavichi.mcprestbridge.modules.tool.dto.ToolRequestView;
import com.veronicadavichi.mcprestbridge.modules.tool.dto.ToolResponseInput;
import com.veronicadavichi.mcprestbridge.modules.tool.dto.ToolResponseView;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.databind.json.JsonMapper;

/** Storage JSON codec and the only place where parameter values are masked for output. */
public final class ToolViews {

    public enum MaskMode {
        DETAIL,
        EXPORT
    }

    private static final JsonMapper JSON = JacksonConfig.mapperForTests();

    private ToolViews() {
    }

    public static ToolRequestInput emptyRequest() {
        return new ToolRequestInput(List.of(), List.of(), List.of(), List.of(),
                new RequestBodyInput("none", List.of(), null));
    }

    public static ToolResponseInput emptyResponse() {
        return new ToolResponseInput(new ResponseSpecInput("json", null, null), null);
    }

    public static ToolRequestInput parseRequest(String json) {
        if (json == null || json.isBlank()) {
            return emptyRequest();
        }
        return JSON.readValue(json, ToolRequestInput.class);
    }

    public static ToolResponseInput parseResponse(String json) {
        if (json == null || json.isBlank()) {
            return emptyResponse();
        }
        return JSON.readValue(json, ToolResponseInput.class);
    }

    public static String writeRequest(ToolRequestInput request) {
        return JSON.writeValueAsString(request);
    }

    public static String writeResponse(ToolResponseInput response) {
        return JSON.writeValueAsString(response);
    }

    public static ToolRequestView requestView(ToolRequestInput request, MaskMode mode) {
        ToolRequestInput source = request == null ? emptyRequest() : request;
        RequestBodyInput body = source.requestBody() == null
                ? new RequestBodyInput("none", List.of(), null) : source.requestBody();
        return new ToolRequestView(
                paramViews(source.pathParams(), mode),
                paramViews(source.headers(), mode),
                paramViews(source.cookies(), mode),
                paramViews(source.queryParams(), mode),
                new RequestBodyView(
                        body.type(), paramViews(body.params(), mode), body.example()));
    }

    public static ToolResponseView responseView(ToolResponseInput response) {
        ToolResponseInput source = response == null ? emptyResponse() : response;
        return new ToolResponseView(specView(source.success()), specView(source.failure()));
    }

    private static List<ParamView> paramViews(List<ParamInput> params, MaskMode mode) {
        if (params == null || params.isEmpty()) {
            return List.of();
        }
        List<ParamView> views = new ArrayList<>();
        for (ParamInput param : params) {
            boolean required = Boolean.TRUE.equals(param.required());
            boolean nonEmpty = Boolean.TRUE.equals(param.nonEmpty());
            boolean sensitive = param.sensitive() == null || param.sensitive();
            String value = param.value();
            String visible;
            if (value == null) {
                visible = null;
            } else if (mode == MaskMode.EXPORT || sensitive) {
                visible = SensitiveValues.MASK;
            } else {
                visible = value;
            }
            BlobConfigInput blob = param.blobConfig();
            BlobConfigView blobView = blob == null ? null
                    : new BlobConfigView(blob.submitAs(), blob.fieldName(), blob.fileName(), blob.contentType());
            views.add(new ParamView(
                    param.originName(), param.mcpName(), param.type(), required, nonEmpty,
                    value == null, sensitive, visible, param.description(), blobView));
        }
        return List.copyOf(views);
    }

    private static ResponseSpecView specView(ResponseSpecInput spec) {
        if (spec == null) {
            return null;
        }
        return new ResponseSpecView(spec.type(), spec.example(), spec.mode());
    }
}
