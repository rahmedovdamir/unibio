package com.unibio.identity;

import com.unibio.identity.application.exception.ExternalAuthenticationException;
import com.unibio.identity.application.model.VerifiedIdentity;
import com.unibio.identity.application.model.VerifiedProfile;
import com.unibio.identity.application.port.out.UniversityIdentityPort;
import com.unibio.identity.domain.model.IdentitySource;
import org.junit.jupiter.api.BeforeEach;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@SpringBootTest
@AutoConfigureMockMvc
public abstract class AbstractIdentityComponentTest {

    protected static final Instant INITIAL_TIME = Instant.parse("2026-12-16T08:00:00Z");

    @Autowired
    protected MockMvc mockMvc;

    @Autowired
    protected JdbcTemplate jdbcTemplate;

    @MockitoBean
    protected UniversityIdentityPort universityIdentity;

    @MockitoBean
    protected Clock clock;

    protected final AtomicReference<Instant> now = new AtomicReference<>(INITIAL_TIME);
    protected final AtomicReference<String> lastState = new AtomicReference<>();
    private final Map<String, VerifiedIdentity> identitiesByCode = new HashMap<>();
    private final Map<String, VerifiedProfile> profilesByReference = new HashMap<>();

    @BeforeEach
    void resetIdentityComponent() {
        jdbcTemplate.update("DELETE FROM identity.login_generations");
        jdbcTemplate.update("DELETE FROM identity.account_consent_revocations");
        jdbcTemplate.update("DELETE FROM identity.account_consents");
        jdbcTemplate.update("DELETE FROM identity.login_attempts");
        jdbcTemplate.update("DELETE FROM identity.local_sessions");
        jdbcTemplate.update("DELETE FROM identity.external_account_links");
        jdbcTemplate.update("DELETE FROM identity.user_roles");
        jdbcTemplate.update("DELETE FROM identity.users");
        identitiesByCode.clear();
        profilesByReference.clear();
        now.set(INITIAL_TIME);
        lastState.set(null);
        Mockito.reset(universityIdentity, clock);
        when(clock.instant()).thenAnswer(invocation -> now.get());
        when(clock.getZone()).thenReturn(ZoneOffset.UTC);
        when(clock.withZone(org.mockito.ArgumentMatchers.any())).thenReturn(clock);

        when(universityIdentity.start(any())).thenAnswer(invocation -> {
            UniversityIdentityPort.StartExternalLoginCommand command = invocation.getArgument(0);
            lastState.set(command.state());
            return new UniversityIdentityPort.ExternalLoginStart(
                    "http://localhost:8082/mock/sso/authorize?request=mock-request",
                    now.get().plusSeconds(120));
        });
        when(universityIdentity.complete(any())).thenAnswer(invocation -> {
            UniversityIdentityPort.CompleteExternalLoginCommand command = invocation.getArgument(0);
            VerifiedIdentity identity = identitiesByCode.get(command.authorizationCode());
            if (identity == null) {
                throw new ExternalAuthenticationException();
            }
            return identity;
        });
        when(universityIdentity.getProfile(any())).thenAnswer(invocation -> {
            UniversityIdentityPort.GetExternalProfileQuery query = invocation.getArgument(0);
            VerifiedProfile profile = profilesByReference.get(query.profileReference());
            if (profile == null || !query.issuer().equals(findIssuer(query.profileReference()))) {
                throw new ExternalAuthenticationException();
            }
            return profile;
        });
    }

    protected void registerMockCode(String code, String issuer, String externalSubject, String displayName) {
        String profileReference = "profile-reference-" + code;
        identitiesByCode.put(code, new VerifiedIdentity(
                issuer, externalSubject, profileReference, IdentitySource.MOCK));
        profilesByReference.put(profileReference, new VerifiedProfile(displayName, IdentitySource.MOCK));
    }

    private String findIssuer(String profileReference) {
        return identitiesByCode.values().stream()
                .filter(identity -> identity.profileReference().equals(profileReference))
                .map(VerifiedIdentity::issuer)
                .findFirst()
                .orElse("");
    }
}
