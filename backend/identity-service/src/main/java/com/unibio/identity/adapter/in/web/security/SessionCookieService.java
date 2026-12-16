package com.unibio.identity.adapter.in.web.security;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;

@Component
@RequiredArgsConstructor
public class SessionCookieService {

    public static final String SESSION_COOKIE = "__Host-unibio";
    public static final String LOGIN_COOKIE = "__Host-unibio-login";
    private static final String LOGIN_COOKIE_PATH = "/api/v1/auth/mirea";

    private final Clock clock;

    public void setSessionCookie(HttpServletResponse response, String token, Instant expiresAt) {
        response.addHeader(HttpHeaders.SET_COOKIE, cookie(SESSION_COOKIE, token, "/", expiresAt, true)
                .toString());
    }

    public void clearSessionCookie(HttpServletResponse response) {
        response.addHeader(HttpHeaders.SET_COOKIE, cookie(
                SESSION_COOKIE, "", "/", Instant.now(clock), true).toString());
    }

    public void setLoginCookie(HttpServletResponse response, String binding, Instant expiresAt) {
        response.addHeader(HttpHeaders.SET_COOKIE, cookie(
                LOGIN_COOKIE, binding, LOGIN_COOKIE_PATH, expiresAt, true).toString());
    }

    public void clearLoginCookie(HttpServletResponse response) {
        response.addHeader(HttpHeaders.SET_COOKIE, cookie(
                LOGIN_COOKIE, "", LOGIN_COOKIE_PATH, Instant.now(clock), true).toString());
    }

    public String readSessionToken(HttpServletRequest request) {
        return readSingleCookie(request, SESSION_COOKIE);
    }

    public String readBrowserBinding(HttpServletRequest request) {
        return readSingleCookie(request, LOGIN_COOKIE);
    }

    private ResponseCookie cookie(
            String name,
            String value,
            String path,
            Instant expiresAt,
            boolean httpOnly) {
        long maxAge = Math.max(0, Duration.between(Instant.now(clock), expiresAt).getSeconds());
        return ResponseCookie.from(name, value)
                .secure(true)
                .httpOnly(httpOnly)
                .sameSite("Lax")
                .path(path)
                .maxAge(maxAge)
                .build();
    }

    private String readSingleCookie(HttpServletRequest request, String name) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) {
            return null;
        }
        String[] values = Arrays.stream(cookies)
                .filter(cookie -> name.equals(cookie.getName()))
                .map(Cookie::getValue)
                .filter(value -> value != null && !value.isBlank())
                .toArray(String[]::new);
        return values.length == 1 ? values[0] : null;
    }
}
