package com.unibio.identity.adapter.in.web;

import com.unibio.identity.AbstractIdentityComponentTest;
import com.unibio.identity.adapter.in.web.security.SessionCookieService;
import com.unibio.identity.application.port.out.LocalSessionRepository;
import com.unibio.identity.application.port.out.TokenHashPort;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MvcResult;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(OutputCaptureExtension.class)
class IdentityWebSecurityTests extends AbstractIdentityComponentTest {

    private static final String CALLBACK = "/api/v1/auth/mirea/callback";
    private static final String SESSION = "/api/v1/auth/session";
    private static final String ME = "/api/v1/me";

    @Autowired
    private LocalSessionRepository sessions;

    @Autowired
    private TokenHashPort tokenHashes;

    @Test
    void successfulMockLoginUsesOpaqueHostCookieAndReturnsOnlyCurrentUser() throws Exception {
        registerMockCode("valid-code", "mock.issuer", "stable-subject", "Mock Student");
        StartedLogin started = startLogin();

        MvcResult callback = callback(started, "valid-code")
                .andExpect(status().isFound())
                .andExpect(header().string(HttpHeaders.LOCATION, "http://localhost:3000/login?status=success"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andExpect(content().string(""))
                .andReturn();
        Cookie session = requiredCookie(callback, SessionCookieService.SESSION_COOKIE);
        String setCookie = callback.getResponse().getHeader(HttpHeaders.SET_COOKIE);

        assertThat(session.getValue()).hasSize(43);
        assertThat(session.getSecure()).isTrue();
        assertThat(session.isHttpOnly()).isTrue();
        assertThat(setCookie).contains("Secure", "HttpOnly", "SameSite=Lax", "Path=/").doesNotContain("Domain=");
        assertThat(sessions.findByTokenHash(session.getValue())).isEmpty();
        assertThat(sessions.findByTokenHash(tokenHashes.hash(session.getValue()))).isPresent();

        String spoofedUser = UUID.randomUUID().toString();
        MvcResult me = mockMvc.perform(get(ME)
                        .secure(true)
                        .cookie(session)
                        .header("X-User-Id", spoofedUser)
                        .header("X-User-Role", "ADMIN"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andExpect(jsonPath("$.userId").isString())
                .andExpect(jsonPath("$.userId").value(not(spoofedUser)))
                .andExpect(jsonPath("$.roles[0]").value("STUDENT"))
                .andExpect(jsonPath("$.displayName").value("Mock Student"))
                .andExpect(jsonPath("$.source").value("MOCK"))
                .andExpect(jsonPath("$.externalSubject").doesNotExist())
                .andReturn();
        assertThat(me.getResponse().getContentAsString())
                .doesNotContain(session.getValue(), "valid-code", "stable-subject");
        String currentUserId = com.jayway.jsonpath.JsonPath.read(
                me.getResponse().getContentAsString(), "$.userId");

        mockMvc.perform(get(SESSION).secure(true).cookie(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.authenticated").value(true))
                .andExpect(jsonPath("$.source").value("MOCK"))
                .andExpect(jsonPath("$.userId").value(currentUserId))
                .andExpect(content().string(not(containsString(session.getValue()))))
                .andExpect(content().string(not(containsString("valid-code"))));
    }

    @Test
    void rejectsUnknownStateWithoutLeakingAuthorizationResponse() throws Exception {
        StartedLogin started = startLogin();

        mockMvc.perform(get(CALLBACK)
                        .secure(true)
                        .param("code", "secret-code")
                        .param("state", "unknown-secret-state")
                        .cookie(started.loginCookie()))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith("application/problem+json"))
                .andExpect(jsonPath("$.code").value("UNKNOWN_STATE"))
                .andExpect(content().string(not(containsString("secret-code"))))
                .andExpect(content().string(not(containsString("unknown-secret-state"))));
        verify(universityIdentity, never()).complete(any());
    }

    @Test
    void rejectsExpiredState() throws Exception {
        registerMockCode("valid-code", "mock.issuer", "stable-subject", "Mock Student");
        StartedLogin started = startLogin();
        now.set(now.get().plusSeconds(121));

        callback(started, "valid-code")
                .andExpect(status().isGone())
                .andExpect(jsonPath("$.code").value("LOGIN_ATTEMPT_EXPIRED"));
        verify(universityIdentity, never()).complete(any());
    }

    @Test
    void rejectsAnotherBrowserLoginAttempt() throws Exception {
        registerMockCode("valid-code", "mock.issuer", "stable-subject", "Mock Student");
        StartedLogin started = startLogin();
        Cookie otherBrowser = new Cookie(SessionCookieService.LOGIN_COOKIE, "another-browser-binding");

        callback(new StartedLogin(started.state(), otherBrowser), "valid-code")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("LOGIN_ATTEMPT_BINDING_INVALID"));
        verify(universityIdentity, never()).complete(any());
    }

    @Test
    void replayedCallbackDoesNotCreateAnotherSession() throws Exception {
        registerMockCode("valid-code", "mock.issuer", "stable-subject", "Mock Student");
        StartedLogin started = startLogin();
        callback(started, "valid-code").andExpect(status().isFound());
        Integer before = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM identity.local_sessions", Integer.class);

        callback(started, "valid-code")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("LOGIN_ATTEMPT_REPLAYED"));

        Integer after = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM identity.local_sessions", Integer.class);
        assertThat(after).isEqualTo(before).isEqualTo(1);
        verify(universityIdentity, times(1)).complete(any());
    }

    @Test
    void expiredSessionIsRejectedEvenWithSpoofedHeaders() throws Exception {
        Cookie session = successfulLogin("valid-code", "subject-one");
        now.set(now.get().plusSeconds(12 * 60 * 60 + 1));

        mockMvc.perform(get(ME)
                        .secure(true)
                        .cookie(session)
                        .header("X-User-Id", UUID.randomUUID().toString())
                        .header("X-User-Role", "ADMIN"))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith("application/problem+json"))
                .andExpect(jsonPath("$.code").value("AUTH_REQUIRED"));
        mockMvc.perform(get(SESSION).secure(true).cookie(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.authenticated").value(false));
    }

    @Test
    void logoutRequiresCsrfToken() throws Exception {
        Cookie session = successfulLogin("valid-code", "subject-one");

        mockMvc.perform(post("/api/v1/auth/logout").secure(true).cookie(session))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith("application/problem+json"));

        mockMvc.perform(get(ME).secure(true).cookie(session))
                .andExpect(status().isOk());
    }

    @Test
    void logoutRevokesServerSessionAndClearsCookie() throws Exception {
        Cookie session = successfulLogin("valid-code", "subject-one");
        MvcResult sessionResponse = mockMvc.perform(get(SESSION).secure(true).cookie(session))
                .andExpect(status().isOk())
                .andReturn();
        Cookie csrf = requiredCookie(sessionResponse, "XSRF-TOKEN");
        assertThat(csrf.getValue()).isNotBlank();

        MvcResult logout = mockMvc.perform(post("/api/v1/auth/logout")
                        .secure(true)
                        .cookie(session, csrf)
                        .header("X-XSRF-TOKEN", csrf.getValue()))
                .andExpect(status().isNoContent())
                .andReturn();
        Cookie cleared = requiredCookie(logout, SessionCookieService.SESSION_COOKIE);
        assertThat(cleared.getValue()).isEmpty();
        assertThat(cleared.getMaxAge()).isZero();
        assertThat(logout.getResponse().getHeaders(HttpHeaders.SET_COOKIE))
                .anySatisfy(value -> assertThat(value)
                        .contains("__Host-unibio=", "Secure", "HttpOnly", "SameSite=Lax", "Path=/"));

        mockMvc.perform(get(ME).secure(true).cookie(session))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH_REQUIRED"));
    }

    @Test
    void identityHeadersNeverAuthenticateARequest() throws Exception {
        mockMvc.perform(get(ME)
                        .secure(true)
                        .header("X-User-Id", UUID.randomUUID().toString())
                        .header("X-User-Role", "ADMIN")
                        .header("X-Verified", "true"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH_REQUIRED"));
    }

    @Test
    void clientIdentityParametersAreNotUsedAsProof() throws Exception {
        String claimedUser = UUID.randomUUID().toString();
        registerMockCode("valid-code", "mock.issuer", "stable-subject", "Mock Student");
        StartedLogin started = startLogin();

        MvcResult callback = mockMvc.perform(get(CALLBACK)
                        .secure(true)
                        .param("code", "valid-code")
                        .param("state", started.state())
                        .param("user_id", claimedUser)
                        .param("verified", "true")
                        .cookie(started.loginCookie()))
                .andExpect(status().isFound())
                .andReturn();
        Cookie session = requiredCookie(callback, SessionCookieService.SESSION_COOKIE);

        mockMvc.perform(get(ME).secure(true).cookie(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.userId").value(not(claimedUser)))
                .andExpect(jsonPath("$.source").value("MOCK"));
    }

    @Test
    void secretsAndAuthorizationCodesDoNotAppearInResponsesOrLogs(CapturedOutput output) throws Exception {
        registerMockCode("code-that-must-not-leak", "mock.issuer", "stable-subject", "Mock Student");
        StartedLogin started = startLogin();
        MvcResult callback = callback(started, "code-that-must-not-leak")
                .andExpect(status().isFound())
                .andReturn();
        Cookie session = requiredCookie(callback, SessionCookieService.SESSION_COOKIE);
        MvcResult me = mockMvc.perform(get(ME).secure(true).cookie(session))
                .andExpect(status().isOk())
                .andReturn();

        assertThat(callback.getResponse().getContentAsString()).doesNotContain(
                "code-that-must-not-leak", started.loginCookie().getValue(), session.getValue());
        assertThat(me.getResponse().getContentAsString()).doesNotContain(
                "code-that-must-not-leak", started.loginCookie().getValue(), session.getValue());
        assertThat(output).doesNotContain(
                "code-that-must-not-leak", started.loginCookie().getValue(), session.getValue());
    }

    private Cookie successfulLogin(String code, String subject) throws Exception {
        registerMockCode(code, "mock.issuer", subject, "Mock Student");
        StartedLogin started = startLogin();
        MvcResult callback = callback(started, code).andExpect(status().isFound()).andReturn();
        return requiredCookie(callback, SessionCookieService.SESSION_COOKIE);
    }

    private StartedLogin startLogin() throws Exception {
        MvcResult result = mockMvc.perform(get("/api/v1/auth/mirea/start").secure(true))
                .andExpect(status().isFound())
                .andExpect(header().string(
                        HttpHeaders.LOCATION,
                        "http://localhost:8082/mock/sso/authorize?request=mock-request"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andReturn();
        Cookie loginCookie = requiredCookie(result, SessionCookieService.LOGIN_COOKIE);
        assertThat(loginCookie.getValue()).hasSize(43);
        assertThat(result.getResponse().getHeader(HttpHeaders.SET_COOKIE))
                .contains("Secure", "HttpOnly", "SameSite=Lax", "Path=/api/v1/auth/mirea")
                .doesNotContain("Domain=");
        return new StartedLogin(lastState.get(), loginCookie);
    }

    private org.springframework.test.web.servlet.ResultActions callback(StartedLogin started, String code)
            throws Exception {
        return mockMvc.perform(get(CALLBACK)
                .secure(true)
                .param("code", code)
                .param("state", started.state())
                .cookie(started.loginCookie()));
    }

    private static Cookie requiredCookie(MvcResult result, String name) {
        Cookie cookie = result.getResponse().getCookie(name);
        assertThat(cookie).as("cookie " + name).isNotNull();
        return cookie;
    }

    private record StartedLogin(String state, Cookie loginCookie) {
    }
}
