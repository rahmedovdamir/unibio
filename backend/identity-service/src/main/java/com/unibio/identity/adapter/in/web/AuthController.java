package com.unibio.identity.adapter.in.web;

import com.unibio.identity.application.port.in.CredentialMireaLoginUseCase;
import com.unibio.identity.application.service.AccountConsentDocument;
import org.springframework.web.bind.annotation.RequestBody;
import com.unibio.identity.adapter.in.web.dto.SessionResponse;
import com.unibio.identity.adapter.in.web.security.SessionCookieService;
import com.unibio.identity.application.model.AuthenticatedUser;
import com.unibio.identity.application.port.in.LogoutUseCase;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/auth")
@RequiredArgsConstructor
public class AuthController {

    private final CredentialMireaLoginUseCase credentialLogin;
    private final AccountConsentDocument consentDocument;
    private final LogoutUseCase logout;
    private final SessionCookieService cookies;

    @GetMapping("/account-consent")
    ResponseEntity<Map<String, String>> consent() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Map.of(
                "version", AccountConsentDocument.VERSION,
                "text", AccountConsentDocument.TEXT,
                "hash", consentDocument.hash(), "purpose", "ACCOUNT_ACCESS", "source", "MOCK"));
    }

    @PostMapping("/mirea/login")
    ResponseEntity<LoginResult> login(
            @RequestBody LoginRequest body,
            HttpServletResponse response) {
        return loginResponse(credentialLogin.login(body.login(), body.password(), body.consentAccepted(),
                body.consentVersion(), body.consentHash()), response);
    }

    @PostMapping("/mirea/mfa")
    ResponseEntity<LoginResult> mfa(
            @RequestBody MfaRequest body,
            HttpServletRequest request, HttpServletResponse response) {
        return loginResponse(credentialLogin.completeMfa(body.challengeReference(),
                cookies.readBrowserBinding(request), body.code()), response);
    }

    private ResponseEntity<LoginResult> loginResponse(
            CredentialMireaLoginUseCase.LoginResponse result,
            HttpServletResponse response) {
        if (result.sessionToken() != null) {
            cookies.setSessionCookie(response, result.sessionToken(), result.expiresAt());
            cookies.clearLoginCookie(response);
        } else {
            cookies.setLoginCookie(response, result.browserBinding(), result.expiresAt());
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(
                new LoginResult(result.status(), result.challengeReference(), result.expiresAt()));
    }

    record LoginRequest(String login, String password, boolean consentAccepted, String consentVersion, String consentHash) {
        @Override
        public String toString() {
            return "LoginRequest[REDACTED]";
        }
    }

    record MfaRequest(String challengeReference, String code) {
        @Override
        public String toString() {
            return "MfaRequest[REDACTED]";
        }
    }

    record LoginResult(String status, String challengeReference, Instant expiresAt) {
    }

    @GetMapping("/session")
    ResponseEntity<SessionResponse> session(Authentication authentication, CsrfToken csrfToken) {
        csrfToken.getToken();
        if (authentication != null && authentication.isAuthenticated()
                && authentication.getPrincipal() instanceof AuthenticatedUser currentUser) {
            return ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .body(SessionResponse.authenticated(currentUser));
        }
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(SessionResponse.anonymous());
    }

    @PostMapping("/logout")
    ResponseEntity<Void> logout(HttpServletRequest request, HttpServletResponse response) {
        logout.logout(cookies.readSessionToken(request));
        cookies.clearSessionCookie(response);
        return ResponseEntity.noContent()
                .cacheControl(CacheControl.noStore())
                .build();
    }
}
