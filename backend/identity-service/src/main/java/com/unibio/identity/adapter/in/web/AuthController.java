package com.unibio.identity.adapter.in.web;

import com.unibio.identity.adapter.in.web.dto.SessionResponse;
import com.unibio.identity.adapter.in.web.security.SessionCookieService;
import com.unibio.identity.application.model.AuthenticatedUser;
import com.unibio.identity.application.port.in.CompleteMireaLoginUseCase;
import com.unibio.identity.application.port.in.LogoutUseCase;
import com.unibio.identity.application.port.in.StartMireaLoginUseCase;
import com.unibio.identity.application.service.LoginFlowPolicy;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/auth")
@RequiredArgsConstructor
public class AuthController {

    private final StartMireaLoginUseCase startLogin;
    private final CompleteMireaLoginUseCase completeLogin;
    private final LogoutUseCase logout;
    private final SessionCookieService cookies;
    private final LoginFlowPolicy loginPolicy;

    @GetMapping("/mirea/start")
    ResponseEntity<Void> start(HttpServletResponse response) {
        StartMireaLoginUseCase.MireaLoginStart start = startLogin.start();
        cookies.setLoginCookie(response, start.browserBinding(), start.expiresAt());
        return ResponseEntity.status(HttpStatus.FOUND)
                .cacheControl(CacheControl.noStore())
                .location(start.authorizationUri())
                .build();
    }

    @GetMapping("/mirea/callback")
    ResponseEntity<Void> callback(
            @RequestParam("code") String code,
            @RequestParam("state") String state,
            HttpServletRequest request,
            HttpServletResponse response) {
        try {
            CompleteMireaLoginUseCase.MireaLoginCompletion completion = completeLogin.complete(
                    new CompleteMireaLoginUseCase.CompleteMireaLoginCommand(
                            state, code, cookies.readBrowserBinding(request)));
            cookies.setSessionCookie(response, completion.sessionToken(), completion.expiresAt());
            return ResponseEntity.status(HttpStatus.FOUND)
                    .cacheControl(CacheControl.noStore())
                    .location(loginPolicy.frontendSuccessUri())
                    .build();
        } finally {
            cookies.clearLoginCookie(response);
        }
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
