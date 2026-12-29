package com.veronicadavichi.mcprestbridge.modules.tenant.dto;

import com.fasterxml.jackson.annotation.JsonSetter;
import java.time.Instant;

public class TenantUpdateRequest {

    private String name;
    private Instant expiresAt;
    private Integer version;
    private boolean nameProvided;
    private boolean expiresAtProvided;
    private boolean codeProvided;

    @JsonSetter("name")
    public void setName(String name) {
        this.name = name;
        this.nameProvided = true;
    }

    @JsonSetter("expiresAt")
    public void setExpiresAt(Instant expiresAt) {
        this.expiresAt = expiresAt;
        this.expiresAtProvided = true;
    }

    @JsonSetter("code")
    public void setCode(String code) {
        this.codeProvided = true;
    }

    public void setVersion(Integer version) {
        this.version = version;
    }

    public String getName() {
        return name;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }

    public Integer getVersion() {
        return version;
    }

    public boolean isNameProvided() {
        return nameProvided;
    }

    public boolean isExpiresAtProvided() {
        return expiresAtProvided;
    }

    public boolean isCodeProvided() {
        return codeProvided;
    }
}
