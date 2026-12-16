package com.unibio.identity.adapter.in.web;

import com.unibio.identity.AbstractIdentityComponentTest;
import com.unibio.identity.adapter.in.web.security.SessionCookieService;
import com.unibio.identity.application.exception.ExternalAuthenticationException;
import com.unibio.identity.application.model.VerifiedIdentity;
import com.unibio.identity.application.model.VerifiedProfile;
import com.unibio.identity.application.port.out.UniversityIdentityPort.CredentialResult;
import com.unibio.identity.application.service.AccountConsentDocument;
import com.unibio.identity.domain.model.IdentitySource;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import java.util.Map;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@ExtendWith(OutputCaptureExtension.class)
class IdentityWebSecurityTests extends AbstractIdentityComponentTest {
    private static final String LOGIN = "/api/v1/auth/mirea/login";
    private static final String MFA = "/api/v1/auth/mirea/mfa";
    @Autowired private AccountConsentDocument document;
    private final com.fasterxml.jackson.databind.ObjectMapper mapper = new com.fasterxml.jackson.databind.ObjectMapper();

    @BeforeEach
    void setupCredentials() {
        when(universityIdentity.login(anyString(), anyString(), eq("student"), eq("mock-password")))
                .thenAnswer(invocation -> new CredentialResult(false, now.get().plusSeconds(120), null, null));
        when(universityIdentity.completeMfa(anyString(), anyString(), anyString())).thenAnswer(invocation -> {
            if (!"123456".equals(invocation.getArgument(2))) throw new ExternalAuthenticationException();
            return authenticated();
        });
    }

    @Test
    void loginMfaCreatesOnlyLocalSessionAndBindsAccountConsent(CapturedOutput output) throws Exception {
        MvcResult challenge = start();
        assertThat(challenge.getResponse().getCookie(SessionCookieService.SESSION_COOKIE)).isNull();
        Cookie browser = challenge.getResponse().getCookie(SessionCookieService.LOGIN_COOKIE);
        assertThat(browser).isNotNull();
        assertThat(browser.getPath()).isEqualTo("/");
        assertThat(browser.getSecure()).isTrue();
        assertThat(browser.isHttpOnly()).isTrue();
        String pending = jdbcTemplate.queryForList("SELECT * FROM identity.account_consents").toString();
        assertThat(pending).contains(document.hash(), "ACCOUNT_ACCESS").doesNotContain("mock-password", "123456");
        assertThat(jdbcTemplate.queryForObject("SELECT user_id FROM identity.account_consents", String.class)).isNull();

        MvcResult completed = mfa(challenge, browser, "123456").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("AUTHENTICATED"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andExpect(jsonPath("$.sessionToken").doesNotExist()).andReturn();
        Cookie session = completed.getResponse().getCookie(SessionCookieService.SESSION_COOKIE);
        assertThat(session).isNotNull();
        assertThat(session.getValue()).hasSize(43);
        String userId = jdbcTemplate.queryForObject("SELECT user_id FROM identity.account_consents", String.class);
        assertThat(userId).isNotBlank();
        assertThat(jdbcTemplate.queryForObject("SELECT token_hash FROM identity.local_sessions", String.class))
                .hasSize(64).isNotEqualTo(session.getValue());
        mockMvc.perform(get("/api/v1/me").secure(true).cookie(session).header("X-User-Id", "spoofed"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.userId").value(userId))
                .andExpect(jsonPath("$.roles[0]").value("STUDENT"))
                .andExpect(jsonPath("$.source").value("MOCK"));
        assertThat(output).doesNotContain("mock-password", "123456", session.getValue(), browser.getValue());
    }

    @Test
    void loginAndMfaRequireCsrf() throws Exception {
        mockMvc.perform(post(LOGIN).secure(true).contentType(MediaType.APPLICATION_JSON).content(loginBody(true)))
                .andExpect(status().isForbidden());
        mockMvc.perform(post(MFA).secure(true).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isForbidden());
        verify(universityIdentity, never()).login(any(), any(), any(), any());
        verify(universityIdentity, never()).completeMfa(any(), any(), any());
    }

    @Test
    void requiresCurrentConsentBeforeSendingCredentials() throws Exception {
        mockMvc.perform(post(LOGIN).secure(true).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(loginBody(false))).andExpect(status().isBadRequest());
        mockMvc.perform(post(LOGIN).secure(true).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(loginBody(true).replace(document.hash(), "wrong-document")))
                .andExpect(status().isBadRequest());
        verify(universityIdentity, never()).login(any(), any(), any(), any());
    }

    @Test
    void rejectsAnotherBrowserAndMissingBindingBeforeRpc() throws Exception {
        var challenge = start();
        mfa(challenge, new Cookie(SessionCookieService.LOGIN_COOKIE, "another-browser"), "123456")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("LOGIN_ATTEMPT_BINDING_INVALID"));
        mfa(challenge, null, "123456").andExpect(status().isBadRequest());
        verify(universityIdentity, never()).completeMfa(any(), any(), any());
    }

    @Test
    void rejectsExpiredAndReplayedChallenges() throws Exception {
        var challenge = start();
        var browser = challenge.getResponse().getCookie(SessionCookieService.LOGIN_COOKIE);
        mfa(challenge, browser, "123456").andExpect(status().isOk());
        mfa(challenge, browser, "123456").andExpect(status().isConflict());
        verify(universityIdentity, times(1)).completeMfa(any(), any(), any());
        var next = start();
        now.set(now.get().plusSeconds(120));
        mfa(next, next.getResponse().getCookie(SessionCookieService.LOGIN_COOKIE), "123456")
                .andExpect(status().isGone());
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM identity.local_sessions", Integer.class)).isEqualTo(1);
    }

    @Test
    void challengeExpiringDuringRpcCannotCreateSession() throws Exception {
        var challenge = start();
        var browser = challenge.getResponse().getCookie(SessionCookieService.LOGIN_COOKIE);
        when(universityIdentity.completeMfa(anyString(), anyString(), anyString())).thenAnswer(invocation -> {
            now.set(now.get().plusSeconds(120));
            return authenticated();
        });
        mfa(challenge, browser, "123456").andExpect(status().isGone());
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM identity.local_sessions", Integer.class)).isZero();
    }

    @Test
    void invalidCodeDoesNotCreateSessionAndAllowsRetry() throws Exception {
        var challenge = start();
        var browser = challenge.getResponse().getCookie(SessionCookieService.LOGIN_COOKIE);
        mfa(challenge, browser, "000000").andExpect(status().isUnauthorized());
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM identity.local_sessions", Integer.class)).isZero();
        mfa(challenge, browser, "123456").andExpect(status().isOk());
    }

    @Test
    void upstreamCanAuthenticateWithoutMfaAndRepeatedLoginRotatesSessions() throws Exception {
        when(universityIdentity.login(any(), any(), any(), any())).thenAnswer(invocation -> authenticated());
        var first = start();
        var firstCookie = first.getResponse().getCookie(SessionCookieService.SESSION_COOKIE);
        assertThat(firstCookie).isNotNull();
        start();
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM identity.users", Integer.class)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM identity.local_sessions WHERE revoked_at IS NULL", Integer.class)).isEqualTo(1);
        mockMvc.perform(get("/api/v1/me").secure(true).cookie(firstCookie)).andExpect(status().isUnauthorized());
    }

    @Test
    void logoutRequiresCsrfAndRevokesSession() throws Exception {
        when(universityIdentity.login(any(), any(), any(), any())).thenAnswer(invocation -> authenticated());
        Cookie session = start().getResponse().getCookie(SessionCookieService.SESSION_COOKIE);
        mockMvc.perform(post("/api/v1/auth/logout").secure(true).cookie(session)).andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/auth/session").secure(true).cookie(session))
                .andExpect(jsonPath("$.authenticated").value(true)).andReturn();
        mockMvc.perform(post("/api/v1/auth/logout").secure(true).cookie(session).with(csrf()))
                .andExpect(status().isNoContent());
        mockMvc.perform(get("/api/v1/me").secure(true).cookie(session)).andExpect(status().isUnauthorized());
    }

    @Test
    void expiredSessionAndSpoofedHeadersCannotAuthenticate() throws Exception {
        when(universityIdentity.login(any(), any(), any(), any())).thenAnswer(invocation -> authenticated());
        Cookie session = start().getResponse().getCookie(SessionCookieService.SESSION_COOKIE);
        now.set(now.get().plusSeconds(12 * 60 * 60));
        mockMvc.perform(get("/api/v1/me").secure(true).cookie(session).header("X-User-Role", "ADMIN"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/v1/me").header("X-User-Id", "spoofed").header("X-Verified", "true"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void malformedJsonDoesNotLeakSecretsAndLegacyRoutesAreDisabled() throws Exception {
        mockMvc.perform(post(LOGIN).secure(true).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"password\":\"secret-password\""))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        mockMvc.perform(get("/api/v1/auth/mirea/start")).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/v1/auth/mirea/callback")).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/v1/auth/account-consent")).andExpect(status().isOk())
                .andExpect(jsonPath("$.hash").value(document.hash())).andExpect(jsonPath("$.source").value("MOCK"));
    }

    private CredentialResult authenticated() {
        return new CredentialResult(true, now.get().plusSeconds(120),
                new VerifiedIdentity("mock.issuer", "stable-subject", "credential-login", IdentitySource.MOCK),
                new VerifiedProfile("Mock Student", IdentitySource.MOCK));
    }

    private MvcResult start() throws Exception {
        return mockMvc.perform(post(LOGIN).secure(true).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(loginBody(true)))
                .andExpect(status().isOk()).andReturn();
    }

    private String loginBody(boolean accepted) throws Exception {
        return mapper.writeValueAsString(Map.of("login", "student", "password", "mock-password",
                "consentAccepted", accepted, "consentVersion", AccountConsentDocument.VERSION,
                "consentHash", document.hash()));
    }

    private ResultActions mfa(MvcResult challenge, Cookie browser, String code) throws Exception {
        String reference = com.jayway.jsonpath.JsonPath.read(challenge.getResponse().getContentAsString(), "$.challengeReference");
        var request = post(MFA).secure(true).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(Map.of("challengeReference", reference, "code", code)));
        if (browser != null) request.cookie(browser);
        return mockMvc.perform(request);
    }
}
