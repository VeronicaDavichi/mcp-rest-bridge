package com.veronicadavichi.mcprestbridge.modules.tag.dto;

import com.fasterxml.jackson.annotation.JsonSetter;

public class TagUpdateRequest {

    private String name;
    private String color;
    private Integer version;
    private boolean nameProvided;
    private boolean colorProvided;

    @JsonSetter("name")
    public void setName(String name) {
        this.name = name;
        this.nameProvided = true;
    }

    @JsonSetter("color")
    public void setColor(String color) {
        this.color = color;
        this.colorProvided = true;
    }

    public void setVersion(Integer version) {
        this.version = version;
    }

    public String getName() {
        return name;
    }

    public String getColor() {
        return color;
    }

    public Integer getVersion() {
        return version;
    }

    public boolean isNameProvided() {
        return nameProvided;
    }

    public boolean isColorProvided() {
        return colorProvided;
    }
}
