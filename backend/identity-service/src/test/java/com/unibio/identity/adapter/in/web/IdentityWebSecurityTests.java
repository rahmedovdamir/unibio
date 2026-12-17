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
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import com.unibio.identity.application.exception.IntegrationUnavailableException;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import com.unibio.identity.application.port.out.UniversityIdentityPort.Bind;
import com.unibio.identity.application.port.out.UniversityIdentityPort.BindReceipt;
import com.unibio.identity.application.port.out.UniversityIdentityPort.LoginStatus;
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
        when(universityIdentity.bind(any())).thenAnswer(invocation -> {
            Bind cmd = invocation.getArgument(0);
            return receipt(cmd);
        });
        when(universityIdentity.login(anyString(), anyString(), eq("student"), eq("mock-password")))
                .thenAnswer(invocation -> new CredentialResult(LoginStatus.CHALLENGE_REQUIRED,
                        now.get().plusSeconds(120), null, null, null, false));
        when(universityIdentity.completeMfa(anyString(), anyString(), anyString())).thenAnswer(invocation -> {
            if (!"123456".equals(invocation.getArgument(2))) throw new ExternalAuthenticationException();
            return authenticated(true);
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
    void accountConsentRevokeEndsSessionsAndRejectsAnEarlierLoginAttempt() throws Exception {
        var first = start();
        var session = mfa(first, first.getResponse().getCookie(SessionCookieService.LOGIN_COOKIE), "123456")
                .andExpect(status().isOk()).andReturn().getResponse().getCookie(SessionCookieService.SESSION_COOKIE);
        var pending = start();
        now.set(now.get().plusSeconds(1));
        mockMvc.perform(post("/api/v1/auth/account-consent/revoke").secure(true).cookie(session))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/v1/auth/account-consent/revoke").secure(true).cookie(session).with(csrf()))
                .andExpect(status().isNoContent());
        mockMvc.perform(get("/api/v1/me").secure(true).cookie(session)).andExpect(status().isUnauthorized());
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM identity.account_consents WHERE user_id IS NOT NULL AND revoked_at IS NULL", Integer.class)).isZero();
        mfa(pending, pending.getResponse().getCookie(SessionCookieService.LOGIN_COOKIE), "123456")
                .andExpect(status().isUnauthorized());
        now.set(now.get().plusSeconds(1));
        var next = start();
        mfa(next, next.getResponse().getCookie(SessionCookieService.LOGIN_COOKIE), "123456")
                .andExpect(status().isOk());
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
        doAnswer(invocation -> {
            now.set(now.get().plusSeconds(120));
            return authenticated(true);
        }).when(universityIdentity).completeMfa(anyString(), anyString(), anyString());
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

    @Test
    void terminalOutcomesDoNotCreateAChallengeOrCookieAndAreExplicit() throws Exception {
        for (var status : new LoginStatus[] { LoginStatus.REQUIRED_ACTION, LoginStatus.FAILED }) {
            doReturn(new CredentialResult(status, now.get(), null, null, null, false))
                    .when(universityIdentity).login(any(), any(), any(), any());
            var result = start().getResponse();
            assertThat(mapper.readTree(result.getContentAsString()).get("status").asText()).isEqualTo(status.name());
            assertThat(result.getCookie(SessionCookieService.SESSION_COOKIE)).isNull();
        }
        verify(universityIdentity, never()).bind(any());
        assertThat(count("login_attempts")).isZero();
        assertThat(count("local_sessions")).isZero();
    }

    @Test
    void repeatedChallengeCannotExtendOriginalDeadlineOrProveMfa() throws Exception {
        var initial = start();
        var browser = initial.getResponse().getCookie(SessionCookieService.LOGIN_COOKIE);
        doReturn(new CredentialResult(LoginStatus.CHALLENGE_REQUIRED, now.get().plusSeconds(600),
                null, null, null, false)).when(universityIdentity).completeMfa(any(), any(), any());
        mfa(initial, browser, "123456").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CHALLENGE_REQUIRED"))
                .andExpect(jsonPath("$.expiresAt").value(now.get().plusSeconds(120).toString()));
        doReturn(authenticated(false)).when(universityIdentity).completeMfa(any(), any(), any());
        mfa(initial, browser, "123456").andExpect(status().isOk());
        assertThat(jdbcTemplate.queryForObject("SELECT mfa_verified_at FROM identity.local_sessions",
                java.sql.Timestamp.class)).isNull();
    }

    @Test
    void lostBindResponseRetriesOnlyTheExactCommandWithoutHoldingAnIdentityTransaction() throws Exception {
        var commands = new java.util.ArrayList<Bind>();
        doAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            return authenticated(true);
        }).when(universityIdentity).completeMfa(any(), any(), any());
        doAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            assertThat(count("pending_login_bindings")).isOne();
            assertThat(count("local_sessions")).isZero();
            Bind command = call.getArgument(0);
            commands.add(command);
            if (commands.size() == 1) throw new IntegrationUnavailableException();
            return receipt(command);
        }).when(universityIdentity).bind(any());
        var challenge = start();
        var browser = challenge.getResponse().getCookie(SessionCookieService.LOGIN_COOKIE);
        mfa(challenge, browser, "123456").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("AUTHENTICATED"));
        assertThat(commands).hasSize(2);
        assertThat(commands.getFirst()).isEqualTo(commands.getLast());
        verify(universityIdentity, times(1)).completeMfa(any(), any(), any());
        assertThat(count("pending_login_bindings")).isZero();
        assertThat(count("local_sessions")).isOne();
    }

    @Test
    void pendingSurvivesFailedRpcAndResumesOnlyFromSameBrowserWithCsrf() throws Exception {
        var initial = start();
        var browser = initial.getResponse().getCookie(SessionCookieService.LOGIN_COOKIE);
        AtomicReference<Bind> first = new AtomicReference<>();
        doAnswer(call -> {
            first.set(call.getArgument(0));
            throw new IntegrationUnavailableException();
        }).when(universityIdentity).bind(any());
        mfa(initial, browser, "123456").andExpect(status().isServiceUnavailable());
        assertThat(count("local_sessions")).isZero();
        assertThat(count("pending_login_bindings")).isOne();
        resume(initial, browser, false).andExpect(status().isForbidden());
        resume(initial, new Cookie(SessionCookieService.LOGIN_COOKIE, "fake"), true)
                .andExpect(status().isBadRequest());
        verify(universityIdentity, times(2)).bind(any());
        doAnswer(call -> {
            Bind retry = call.getArgument(0);
            assertThat(retry).isEqualTo(first.get());
            return receipt(retry);
        }).when(universityIdentity).bind(any());
        now.set(now.get().plusSeconds(20));
        var done = resume(initial, browser, true).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("AUTHENTICATED")).andReturn();
        assertThat(done.getResponse().getContentAsString()).doesNotContain(first.get().pendingReference().toString());
        assertThat(jdbcTemplate.queryForObject("SELECT mfa_verified_at FROM identity.local_sessions",
                java.sql.Timestamp.class).toInstant()).isEqualTo(INITIAL_TIME);
        resume(initial, browser, true).andExpect(status().isConflict());
        verify(universityIdentity, times(1)).completeMfa(any(), any(), any());
    }

    @Test
    void noSessionOnWrongReceiptUserOrExpiredBind() throws Exception {
        var challenge = start();
        var browser = challenge.getResponse().getCookie(SessionCookieService.LOGIN_COOKIE);
        doAnswer(call -> {
            Bind cmd = call.getArgument(0);
            return new BindReceipt(UUID.randomUUID(), UUID.randomUUID(), cmd.generation(),
                    cmd.pendingReference(), now.get().plusSeconds(60));
        }).when(universityIdentity).bind(any());
        mfa(challenge, browser, "123456").andExpect(status().isUnauthorized());
        assertThat(count("local_sessions")).isZero();
        now.set(now.get().plusSeconds(121));
        resume(challenge, browser, true).andExpect(status().isGone());
        assertThat(count("local_sessions")).isZero();
    }

    @Test
    void boundedResumeAndPendingGenerationCloseAnUncertainOldSession() throws Exception {
        var first = start();
        var browser = first.getResponse().getCookie(SessionCookieService.LOGIN_COOKIE);
        Cookie old = mfa(first, browser, "123456").andReturn().getResponse().getCookie(SessionCookieService.SESSION_COOKIE);
        var second = start();
        var next = second.getResponse().getCookie(SessionCookieService.LOGIN_COOKIE);
        doThrow(new IntegrationUnavailableException()).when(universityIdentity).bind(any());
        mfa(second, next, "123456").andExpect(status().isServiceUnavailable());
        mockMvc.perform(get("/api/v1/me").secure(true).cookie(old)).andExpect(status().isUnauthorized());
        for (int i = 0; i < 5; i++) resume(second, next, true).andExpect(status().isServiceUnavailable());
        resume(second, next, true).andExpect(status().isUnauthorized());
        assertThat(count("local_sessions")).isOne();
    }

    @Test
    void lateReceiptCannotRotateNewerSessionAndLogoutOfOldTokenDoesNotTouchIt() throws Exception {
        var generation = new AtomicInteger();
        var stale = new AtomicReference<Bind>();
        doAnswer(call -> {
            Bind cmd = call.getArgument(0);
            int i = generation.incrementAndGet();
            if (i == 2 || i == 3) {
                stale.set(cmd);
                throw new IntegrationUnavailableException();
            }
            return receipt(cmd);
        }).when(universityIdentity).bind(any());
        var first = start();
        Cookie old = mfa(first, first.getResponse().getCookie(SessionCookieService.LOGIN_COOKIE), "123456")
                .andReturn().getResponse().getCookie(SessionCookieService.SESSION_COOKIE);
        var lost = start();
        var browser = lost.getResponse().getCookie(SessionCookieService.LOGIN_COOKIE);
        mfa(lost, browser, "123456").andExpect(status().isServiceUnavailable());
        var newer = start();
        Cookie active = mfa(newer, newer.getResponse().getCookie(SessionCookieService.LOGIN_COOKIE), "123456")
                .andReturn().getResponse().getCookie(SessionCookieService.SESSION_COOKIE);
        resume(lost, browser, true).andExpect(status().isUnauthorized());
        assertThat(stale.get().generation()).isEqualTo(2);
        mockMvc.perform(post("/api/v1/auth/logout").secure(true).with(csrf()).cookie(old))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/v1/me").secure(true).cookie(active)).andExpect(status().isOk());
        assertThat(count("users")).isOne();
    }

    @Test
    void revokedConsentRollsBackActivationAndProfileAloneNeverSetsMfaTime() throws Exception {
        var initial = start();
        var browser = initial.getResponse().getCookie(SessionCookieService.LOGIN_COOKIE);
        doAnswer(call -> {
            jdbcTemplate.update("UPDATE identity.account_consents SET revoked_at = ?", java.sql.Timestamp.from(now.get()));
            return receipt(call.getArgument(0));
        }).when(universityIdentity).bind(any());
        mfa(initial, browser, "123456").andExpect(status().isUnauthorized());
        assertThat(count("local_sessions")).isZero();
        assertThat(count("pending_login_bindings")).isOne();
    }

    @Test
    void refusesToPlaceAMockUserInThePulseNamespace() throws Exception {
        var result = new CredentialResult(LoginStatus.AUTHENTICATED, now.get().plusSeconds(120),
                new VerifiedIdentity("urn:unibio:provider:pulse", "synthetic", "profile", IdentitySource.MOCK),
                new VerifiedProfile("Synthetic", IdentitySource.MOCK), UUID.randomUUID(), false);
        doReturn(result).when(universityIdentity).login(any(), any(), any(), any());
        mockMvc.perform(post(LOGIN).secure(true).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(loginBody(true))).andExpect(status().isUnauthorized());
        verify(universityIdentity, never()).bind(any());
        assertThat(count("users")).isZero();
    }

    private int count(String table) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM identity." + table, Integer.class);
    }

    private ResultActions resume(MvcResult challenge, Cookie browser, boolean hasCsrf) throws Exception {
        String reference = com.jayway.jsonpath.JsonPath.read(challenge.getResponse().getContentAsString(), "$.challengeReference");
        var request = post("/api/v1/auth/mirea/resume").secure(true)
                .contentType(MediaType.APPLICATION_JSON).cookie(browser)
                .content(mapper.writeValueAsString(Map.of("challengeReference", reference)));
        return mockMvc.perform(hasCsrf ? request.with(csrf()) : request);
    }

    private BindReceipt receipt(Bind cmd) {
        return new BindReceipt(UUID.randomUUID(), cmd.userId(), cmd.generation(), cmd.pendingReference(),
                now.get().plusSeconds(3600));
    }

    @Test
    void pulseStepUpUpdatesOnlyCurrentSessionAfterMatchingMfa() throws Exception {
        var pulse = new CredentialResult(LoginStatus.AUTHENTICATED, now.get().plusSeconds(420),
                new VerifiedIdentity("urn:unibio:provider:pulse", "student", "credential-login", IdentitySource.PULSE),
                new VerifiedProfile("Student", IdentitySource.PULSE), UUID.randomUUID(), false);
        org.mockito.Mockito.doReturn(pulse).when(universityIdentity).completeMfa(anyString(), anyString(), eq("123456"));
        var first = start();
        var session = mfa(first, first.getResponse().getCookie(SessionCookieService.LOGIN_COOKIE), "123456")
                .andExpect(status().isOk()).andReturn().getResponse().getCookie(SessionCookieService.SESSION_COOKIE);
        String query = "SELECT mfa_verified_at FROM identity.local_sessions";
        var initial = jdbcTemplate.queryForObject(query, java.sql.Timestamp.class).toInstant();
        assertThat(initial).isEqualTo(now.get());
        now.set(now.get().plusSeconds(301));
        var challenge = mockMvc.perform(post("/api/v1/auth/step-up").secure(true).cookie(session).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(loginBody(false)))
                .andExpect(status().isOk()).andReturn();
        String reference = com.jayway.jsonpath.JsonPath.read(challenge.getResponse().getContentAsString(), "$.challengeReference");
        var request = post("/api/v1/auth/step-up/mfa").secure(true).cookie(session).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(
                        Map.of("challengeReference", reference, "code", "123456")));
        org.mockito.Mockito.doReturn(authenticated(), pulse).when(universityIdentity)
                .completeMfa(eq(reference), anyString(), eq("123456"));
        mockMvc.perform(request).andExpect(jsonPath("$.status").value("FAILED"));
        assertThat(jdbcTemplate.queryForObject(query, java.sql.Timestamp.class).toInstant()).isEqualTo(initial);
        mockMvc.perform(request).andExpect(jsonPath("$.status").value("VERIFIED"));
        assertThat(jdbcTemplate.queryForObject(query, java.sql.Timestamp.class).toInstant()).isEqualTo(now.get());
        mockMvc.perform(get("/api/v1/me").secure(true).cookie(session)).andExpect(status().isOk());
    }

    private CredentialResult authenticated() { return authenticated(false); }

    private CredentialResult authenticated(boolean mfa) {
        return new CredentialResult(LoginStatus.AUTHENTICATED, now.get().plusSeconds(120),
                new VerifiedIdentity("mock.issuer", "stable-subject", "credential-login", IdentitySource.MOCK),
                new VerifiedProfile("Mock Student", IdentitySource.MOCK), UUID.randomUUID(), mfa);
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
