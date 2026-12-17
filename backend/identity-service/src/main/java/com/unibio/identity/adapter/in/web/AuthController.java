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
    private final com.unibio.identity.application.port.out.AccountConsentRepository consents;
    private final LogoutUseCase logout;
    private final SessionCookieService cookies;

    @GetMapping("/account-consent")
    ResponseEntity<Map<String, String>> consent() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Map.of(
                "version", consentDocument.version(),
                "text", consentDocument.text(),
                "hash", consentDocument.hash(), "purpose", "ACCOUNT_ACCESS", "source", consentDocument.source()));
    }

    @PostMapping("/account-consent/revoke")
    ResponseEntity<Void> revokeConsent(@org.springframework.security.core.annotation.AuthenticationPrincipal AuthenticatedUser actor,
                                       HttpServletResponse response) {
        consents.revoke(actor.user().id());
        cookies.clearSessionCookie(response);
        cookies.clearLoginCookie(response);
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    @PostMapping("/step-up")
    ResponseEntity<LoginResult> stepUp(Authentication authentication, @RequestBody LoginRequest body) {
        return stepUpResponse(credentialLogin.startStepUp((AuthenticatedUser) authentication.getPrincipal(),
                body.login(), body.password()));
    }

    @PostMapping("/step-up/mfa")
    ResponseEntity<LoginResult> verifyStepUp(Authentication authentication, @RequestBody MfaRequest body) {
        return stepUpResponse(credentialLogin.verifyStepUp((AuthenticatedUser) authentication.getPrincipal(),
                body.challengeReference(), body.code()));
    }

    private ResponseEntity<LoginResult> stepUpResponse(CredentialMireaLoginUseCase.LoginResponse result) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(
                new LoginResult(result.status(), result.challengeReference(), result.expiresAt()));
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

    @PostMapping("/mirea/resume")
    ResponseEntity<LoginResult> resume(@RequestBody ResumeRequest body,
                                       HttpServletRequest request, HttpServletResponse response) {
        return loginResponse(credentialLogin.resume(body.challengeReference(), cookies.readBrowserBinding(request)),
                response);
    }

    record ResumeRequest(String challengeReference) {
        @Override public String toString() { return "ResumeRequest[REDACTED]"; }
    }

    private ResponseEntity<LoginResult> loginResponse(
            CredentialMireaLoginUseCase.LoginResponse result,
            HttpServletResponse response) {
        if (result.sessionToken() != null) {
            cookies.setSessionCookie(response, result.sessionToken(), result.expiresAt());
            cookies.clearLoginCookie(response);
        } else if (result.browserBinding() != null) {
            cookies.setLoginCookie(response, result.browserBinding(), result.expiresAt());
        } else {
            cookies.clearLoginCookie(response);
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
        @Override public String toString() { return "LoginResult[" + status + "]"; }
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
