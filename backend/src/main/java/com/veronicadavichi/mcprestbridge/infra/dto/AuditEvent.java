package com.veronicadavichi.mcprestbridge.infra.dto;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Immutable audit event. tenantId is carried explicitly so async writers never
 * depend on a request ThreadLocal.
 */
public final class AuditEvent {

    private static final Set<String> SOURCES = Set.of("CONSOLE", "MCP");
    private static final Set<String> RESULTS = Set.of("SUCCESS", "FAIL");

    private final long tenantId;
    private final String source;
    private final String action;
    private final Long userId;
    private final String userName;
    private final Long tokenId;
    private final String tokenName;
    private final String targetType;
    private final Long targetId;
    private final String targetName;
    private final Long serviceId;
    private final Long toolId;
    private final Long resourceId;
    private final String requestId;
    private final String method;
    private final String result;
    private final String errorCode;
    private final String errorMessage;
    private final Integer durationMs;
    private final String clientIp;
    private final String userAgent;
    private final Map<String, Object> detail;
    private final Instant createdAt;

    private AuditEvent(Builder builder) {
        this.tenantId = builder.tenantId;
        this.source = builder.source;
        this.action = builder.action;
        this.userId = builder.userId;
        this.userName = builder.userName;
        this.tokenId = builder.tokenId;
        this.tokenName = builder.tokenName;
        this.targetType = builder.targetType;
        this.targetId = builder.targetId;
        this.targetName = builder.targetName;
        this.serviceId = builder.serviceId;
        this.toolId = builder.toolId;
        this.resourceId = builder.resourceId;
        this.requestId = builder.requestId;
        this.method = builder.method;
        this.result = builder.result;
        this.errorCode = builder.errorCode;
        this.errorMessage = builder.errorMessage;
        this.durationMs = builder.durationMs;
        this.clientIp = builder.clientIp;
        this.userAgent = builder.userAgent;
        this.detail = Collections.unmodifiableMap(new LinkedHashMap<>(builder.detail));
        this.createdAt = builder.createdAt;
    }

    public static Builder builder(long tenantId, String source, String action) {
        return new Builder(tenantId, source, action);
    }

    public long getTenantId() {
        return tenantId;
    }

    public String getSource() {
        return source;
    }

    public String getAction() {
        return action;
    }

    public Long getUserId() {
        return userId;
    }

    public String getUserName() {
        return userName;
    }

    public Long getTokenId() {
        return tokenId;
    }

    public String getTokenName() {
        return tokenName;
    }

    public String getTargetType() {
        return targetType;
    }

    public Long getTargetId() {
        return targetId;
    }

    public String getTargetName() {
        return targetName;
    }

    public Long getServiceId() {
        return serviceId;
    }

    public Long getToolId() {
        return toolId;
    }

    public Long getResourceId() {
        return resourceId;
    }

    public String getRequestId() {
        return requestId;
    }

    public String getMethod() {
        return method;
    }

    public String getResult() {
        return result;
    }

    public String getErrorCode() {
        return errorCode;
    }

    public String getErrorMessage() {
        return errorMessage;
    }

    public Integer getDurationMs() {
        return durationMs;
    }

    public String getClientIp() {
        return clientIp;
    }

    public String getUserAgent() {
        return userAgent;
    }

    public Map<String, Object> getDetail() {
        return detail;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public static final class Builder {

        private final long tenantId;
        private final String source;
        private final String action;
        private Long userId;
        private String userName;
        private Long tokenId;
        private String tokenName;
        private String targetType;
        private Long targetId;
        private String targetName;
        private Long serviceId;
        private Long toolId;
        private Long resourceId;
        private String requestId;
        private String method;
        private String result = "SUCCESS";
        private String errorCode;
        private String errorMessage;
        private Integer durationMs;
        private String clientIp;
        private String userAgent;
        private Map<String, Object> detail = Map.of();
        private Instant createdAt = Instant.now();

        private Builder(long tenantId, String source, String action) {
            this.tenantId = tenantId;
            this.source = source;
            this.action = action;
        }

        public Builder userId(Long userId) {
            this.userId = userId;
            return this;
        }

        public Builder userName(String userName) {
            this.userName = userName;
            return this;
        }

        public Builder tokenId(Long tokenId) {
            this.tokenId = tokenId;
            return this;
        }

        public Builder tokenName(String tokenName) {
            this.tokenName = tokenName;
            return this;
        }

        public Builder targetType(String targetType) {
            this.targetType = targetType;
            return this;
        }

        public Builder targetId(Long targetId) {
            this.targetId = targetId;
            return this;
        }

        public Builder targetName(String targetName) {
            this.targetName = targetName;
            return this;
        }

        public Builder serviceId(Long serviceId) {
            this.serviceId = serviceId;
            return this;
        }

        public Builder toolId(Long toolId) {
            this.toolId = toolId;
            return this;
        }

        public Builder resourceId(Long resourceId) {
            this.resourceId = resourceId;
            return this;
        }

        public Builder requestId(String requestId) {
            this.requestId = requestId;
            return this;
        }

        public Builder method(String method) {
            this.method = method;
            return this;
        }

        public Builder result(String result) {
            this.result = result;
            return this;
        }

        public Builder errorCode(String errorCode) {
            this.errorCode = errorCode;
            return this;
        }

        public Builder errorMessage(String errorMessage) {
            this.errorMessage = errorMessage;
            return this;
        }

        public Builder durationMs(Integer durationMs) {
            this.durationMs = durationMs;
            return this;
        }

        public Builder clientIp(String clientIp) {
            this.clientIp = clientIp;
            return this;
        }

        public Builder userAgent(String userAgent) {
            this.userAgent = userAgent;
            return this;
        }

        public Builder detail(Map<String, ?> detail) {
            this.detail = detail == null ? Map.of() : new LinkedHashMap<>(detail);
            return this;
        }

        public Builder createdAt(Instant createdAt) {
            this.createdAt = createdAt;
            return this;
        }

        public AuditEvent build() {
            if (tenantId <= 0) {
                throw new IllegalArgumentException("tenantId must be positive");
            }
            if (source == null || !SOURCES.contains(source)) {
                throw new IllegalArgumentException("source must be CONSOLE or MCP");
            }
            if (action == null || action.isBlank()) {
                throw new IllegalArgumentException("action is required");
            }
            if (result == null || !RESULTS.contains(result)) {
                throw new IllegalArgumentException("result must be SUCCESS or FAIL");
            }
            if (createdAt == null) {
                throw new IllegalArgumentException("createdAt is required");
            }
            return new AuditEvent(this);
        }
    }
}
