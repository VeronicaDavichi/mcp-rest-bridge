package com.veronicadavichi.mcprestbridge.infra.entity;

/** Minimal cross-tenant projection used by artifact cleanup. */
public class ArtifactCleanupRow {

    private Long id;
    private Long tenantId;
    private String storageType;
    private String storageKey;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getTenantId() { return tenantId; }
    public void setTenantId(Long tenantId) { this.tenantId = tenantId; }
    public String getStorageType() { return storageType; }
    public void setStorageType(String storageType) { this.storageType = storageType; }
    public String getStorageKey() { return storageKey; }
    public void setStorageKey(String storageKey) { this.storageKey = storageKey; }
}
