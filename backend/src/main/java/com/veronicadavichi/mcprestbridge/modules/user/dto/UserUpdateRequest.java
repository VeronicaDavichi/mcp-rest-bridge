package com.veronicadavichi.mcprestbridge.modules.user.dto;

import com.fasterxml.jackson.annotation.JsonSetter;

public class UserUpdateRequest {

    private String displayName;
    private String email;
    private String role;
    private boolean displayNameProvided;
    private boolean emailProvided;
    private boolean roleProvided;

    @JsonSetter("displayName")
    public void setDisplayName(String displayName) {
        this.displayName = displayName;
        this.displayNameProvided = true;
    }

    @JsonSetter("email")
    public void setEmail(String email) {
        this.email = email;
        this.emailProvided = true;
    }

    @JsonSetter("role")
    public void setRole(String role) {
        this.role = role;
        this.roleProvided = true;
    }

    public String getDisplayName() {
        return displayName;
    }

    public String getEmail() {
        return email;
    }

    public String getRole() {
        return role;
    }

    public boolean isDisplayNameProvided() {
        return displayNameProvided;
    }

    public boolean isEmailProvided() {
        return emailProvided;
    }

    public boolean isRoleProvided() {
        return roleProvided;
    }
}
