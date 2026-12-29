package com.veronicadavichi.mcprestbridge.modules.auth.controller;

import com.veronicadavichi.mcprestbridge.auth.AuthContext;
import com.veronicadavichi.mcprestbridge.auth.AuthContext.Principal;
import com.veronicadavichi.mcprestbridge.auth.AuthCookies;
import com.veronicadavichi.mcprestbridge.common.ApiResponse;
import com.veronicadavichi.mcprestbridge.config.StartupGuard;
import com.veronicadavichi.mcprestbridge.modules.auth.dto.ChangePasswordRequest;
import com.veronicadavichi.mcprestbridge.modules.auth.dto.LoginRequest;
import com.veronicadavichi.mcprestbridge.modules.auth.dto.LoginResponse;
import com.veronicadavichi.mcprestbridge.modules.auth.dto.MeResponse;
import com.veronicadavichi.mcprestbridge.modules.auth.service.AuthService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    private final AuthService authService;
    private final StartupGuard startupGuard;

    public AuthController(AuthService authService, StartupGuard startupGuard) {
        this.authService = authService;
        this.startupGuard = startupGuard;
    }

    @PostMapping("/login")
    public ApiResponse<LoginResponse> login(
            @RequestBody LoginRequest request,
            HttpServletRequest servletRequest,
            HttpServletResponse response) {
        AuthService.LoginResult result = authService.login(request, clientIp(servletRequest));
        AuthCookies.set(response, result.token(), result.ttlMinutes(), secure());
        return ApiResponse.success(result.user());
    }

    @PostMapping("/logout")
    public ApiResponse<Void> logout(HttpServletResponse response) {
        Principal principal = AuthContext.current();
        authService.logout(principal);
        AuthCookies.clear(response, secure());
        return ApiResponse.success(null);
    }

    @GetMapping("/me")
    public ApiResponse<MeResponse> me() {
        return ApiResponse.success(authService.me(AuthContext.require()));
    }

    @PostMapping("/change-password")
    public ApiResponse<Void> changePassword(
            @RequestBody ChangePasswordRequest request, HttpServletResponse response) {
        AuthService.ChangePasswordResult result =
                authService.changePassword(AuthContext.require(), request);
        AuthCookies.set(response, result.token(), result.ttlMinutes(), secure());
        return ApiResponse.success(null);
    }

    private boolean secure() {
        return startupGuard.properties().prodProfile();
    }

    private static String clientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            int comma = forwarded.indexOf(',');
            return (comma >= 0 ? forwarded.substring(0, comma) : forwarded).trim();
        }
        return request.getRemoteAddr();
    }
}
