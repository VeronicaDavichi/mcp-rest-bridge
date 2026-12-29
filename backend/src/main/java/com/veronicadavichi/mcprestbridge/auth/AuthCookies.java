package com.veronicadavichi.mcprestbridge.auth;

import jakarta.servlet.http.HttpServletResponse;
import java.time.Duration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;

/** Console JWT cookie attributes (U2): HttpOnly, Path=/, SameSite=Lax, Secure in prod. */
public final class AuthCookies {

    private AuthCookies() {
    }

    public static void set(HttpServletResponse response, String token, int ttlMinutes, boolean secure) {
        ResponseCookie cookie = ResponseCookie.from(AuthFilter.COOKIE_NAME, token)
                .httpOnly(true)
                .path("/")
                .sameSite("Lax")
                .maxAge(Duration.ofMinutes(ttlMinutes))
                .secure(secure)
                .build();
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
    }

    public static void clear(HttpServletResponse response, boolean secure) {
        ResponseCookie cookie = ResponseCookie.from(AuthFilter.COOKIE_NAME, "")
                .httpOnly(true)
                .path("/")
                .sameSite("Lax")
                .maxAge(Duration.ZERO)
                .secure(secure)
                .build();
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
    }
}
