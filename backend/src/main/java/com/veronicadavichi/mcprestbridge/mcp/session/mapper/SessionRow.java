package com.veronicadavichi.mcprestbridge.mcp.session.mapper;

import java.time.Instant;

public class SessionRow {

    private String sessionId;
    private Long tenantId;
    private Long tokenId;
    private String transport;
    private String negotiatedVersion;
    private String clientInfoJson;
    private Instant createdAt;
    private Instant lastSeenAt;
    private Instant expiresAt;

    public String getSessionId() {
        return sessionId;
    }

    public void setSessionId(String sessionId) {
        this.sessionId = sessionId;
    }

    public Long getTenantId() {
        return tenantId;
    }

    public void setTenantId(Long tenantId) {
        this.tenantId = tenantId;
    }

    public Long getTokenId() {
        return tokenId;
    }

    public void setTokenId(Long tokenId) {
        this.tokenId = tokenId;
    }

    public String getTransport() {
        return transport;
    }

    public void setTransport(String transport) {
        this.transport = transport;
    }

    public String getNegotiatedVersion() {
        return negotiatedVersion;
    }

    public void setNegotiatedVersion(String negotiatedVersion) {
        this.negotiatedVersion = negotiatedVersion;
    }

    public String getClientInfoJson() {
        return clientInfoJson;
    }

    public void setClientInfoJson(String clientInfoJson) {
        this.clientInfoJson = clientInfoJson;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Instant createdAt) {
        this.createdAt = createdAt;
    }

    public Instant getLastSeenAt() {
        return lastSeenAt;
    }

    public void setLastSeenAt(Instant lastSeenAt) {
        this.lastSeenAt = lastSeenAt;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }

    public void setExpiresAt(Instant expiresAt) {
        this.expiresAt = expiresAt;
    }
}
