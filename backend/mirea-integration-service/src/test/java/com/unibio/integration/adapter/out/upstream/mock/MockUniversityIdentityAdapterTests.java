package com.unibio.integration.adapter.out.upstream.mock;

import com.unibio.integration.application.port.in.CompleteUniversityLoginCommand;
import com.unibio.integration.application.port.in.GetUniversityProfileQuery;
import com.unibio.integration.application.port.in.StartUniversityLoginCommand;
import com.unibio.integration.domain.exception.UniversityIdentityException;
import com.unibio.integration.domain.model.IntegrationSource;
import com.unibio.integration.domain.model.UniversityAuthorizationResponse;
import com.unibio.integration.domain.model.UniversityLoginStart;
import com.unibio.integration.domain.model.UniversityProfile;
import com.unibio.integration.domain.model.VerifiedUniversityIdentity;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MockUniversityIdentityAdapterTests {

    private static final Instant NOW = Instant.parse("2026-12-16T08:00:00Z");
    private static final URI CALLBACK = URI.create("http://localhost:8081/api/v1/auth/mirea/callback");

    private MutableClock clock;
    private MockUniversityIdentityAdapter adapter;

    @BeforeEach
    void setUp() {
        clock = new MutableClock(NOW);
        MockUniversityIdentityProperties properties = new MockUniversityIdentityProperties();
        properties.getAllowedRedirectUris().clear();
        properties.getAllowedRedirectUris().add(CALLBACK);
        adapter = new MockUniversityIdentityAdapter(properties, clock);
    }

    @Test
    void returnsExplicitMockIdentityAndConsumesCodeAndProfileReferenceOnce() {
        UniversityLoginStart start = adapter.start(new StartUniversityLoginCommand("state-123", CALLBACK));
        String requestId = start.authorizationUrl().substring(start.authorizationUrl().indexOf("request=") + 8);
        UniversityAuthorizationResponse authorization = adapter.authorizationResponse(requestId);

        VerifiedUniversityIdentity verified = adapter.complete(new CompleteUniversityLoginCommand(
                authorization.authorizationCode(), authorization.state(), CALLBACK));
        UniversityProfile profile = adapter.getProfile(new GetUniversityProfileQuery(
                verified.profileReference(), verified.issuer(), verified.externalSubject()));

        assertThat(verified.source()).isEqualTo(IntegrationSource.MOCK);
        assertThat(verified.issuer()).isEqualTo("mock.identity.unibio.local");
        assertThat(verified.externalSubject()).isEqualTo("mock-student-001");
        assertThat(profile.source()).isEqualTo(IntegrationSource.MOCK);
        assertThat(profile.displayName()).isEqualTo("Mock Student");
        assertThatThrownBy(() -> adapter.complete(new CompleteUniversityLoginCommand(
                authorization.authorizationCode(), authorization.state(), CALLBACK)))
                .isInstanceOf(UniversityIdentityException.class);
        assertThatThrownBy(() -> adapter.getProfile(new GetUniversityProfileQuery(
                verified.profileReference(), verified.issuer(), verified.externalSubject())))
                .isInstanceOf(UniversityIdentityException.class);
    }

    @Test
    void rejectsExpiredCode() {
        UniversityLoginStart start = adapter.start(new StartUniversityLoginCommand("state-123", CALLBACK));
        String requestId = start.authorizationUrl().substring(start.authorizationUrl().indexOf("request=") + 8);
        UniversityAuthorizationResponse authorization = adapter.authorizationResponse(requestId);
        clock.instant = NOW.plusSeconds(121);

        assertThatThrownBy(() -> adapter.complete(new CompleteUniversityLoginCommand(
                authorization.authorizationCode(), authorization.state(), CALLBACK)))
                .isInstanceOf(UniversityIdentityException.class);
    }

    @Test
    void rejectsUnregisteredRedirectUri() {
        assertThatThrownBy(() -> adapter.start(new StartUniversityLoginCommand(
                "state-123", URI.create("https://attacker.example/callback"))))
                .isInstanceOf(UniversityIdentityException.class);
    }

    private static final class MutableClock extends Clock {

        private Instant instant;

        private MutableClock(Instant instant) {
            this.instant = instant;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }
}
