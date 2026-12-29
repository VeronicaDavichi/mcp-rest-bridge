package com.veronicadavichi.mcprestbridge.modules.service.model;

public class ServiceTagLink {

    private Long serviceId;
    private Long tagId;

    public Long getServiceId() {
        return serviceId;
    }

    public void setServiceId(Long serviceId) {
        this.serviceId = serviceId;
    }

    public Long getTagId() {
        return tagId;
    }

    public void setTagId(Long tagId) {
        this.tagId = tagId;
    }
}
