package com.unibio.identity.adapter.out.university;

import com.unibio.identity.application.port.out.UniversityIdentityPort;
import com.unibio.identity.domain.model.IdentitySource;
import com.unibio.integration.grpc.contract.CompleteLoginRequest;
import com.unibio.integration.grpc.contract.CredentialLoginRequest;
import com.unibio.integration.grpc.contract.UniversityLoginResult;
import com.unibio.integration.grpc.contract.UniversityLoginStatus;
import com.unibio.identity.application.exception.ExternalAuthenticationException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.unibio.integration.grpc.contract.CompleteLoginResponse;
import com.unibio.integration.grpc.contract.GetVerifiedProfileRequest;
import com.unibio.integration.grpc.contract.GetVerifiedProfileResponse;
import com.unibio.integration.grpc.contract.StartLoginRequest;
import com.unibio.integration.grpc.contract.StartLoginResponse;
import com.unibio.integration.grpc.contract.UniversityIdentityServiceGrpc;
import com.unibio.integration.grpc.contract.UniversityIdentitySource;
import io.grpc.ManagedChannel;
import io.grpc.Metadata;
import io.grpc.Server;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.grpc.ServerInterceptors;
import io.grpc.inprocess.InProcessChannelBuilder;
import io.grpc.inprocess.InProcessServerBuilder;
import io.grpc.stub.StreamObserver;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class UniversityIdentityGrpcAdapterTests {

    private static final Instant NOW = Instant.parse("2026-12-16T08:00:00Z");
    private static final Metadata.Key<String> AUTHORIZATION = Metadata.Key.of(
            "authorization", Metadata.ASCII_STRING_MARSHALLER);

    private final AtomicReference<String> authorization = new AtomicReference<>();

    private ManagedChannel channel;
    private Server server;
    private UniversityIdentityGrpcAdapter adapter;
    private IntegrationGrpcClientProperties properties;

    @BeforeEach
    void setUp() throws Exception {
        properties = new IntegrationGrpcClientProperties();
        properties.setDeadline(Duration.ofSeconds(1));
        properties.getServiceIdentity().setIssuer("unibio-internal");
        properties.getServiceIdentity().setAudience("mirea-integration-service");
        properties.getServiceIdentity().setSubject("identity-service");
        properties.getServiceIdentity().setSigningKey(Base64.getEncoder().encodeToString(
                "identity-grpc-contract-test-key-32".getBytes(StandardCharsets.UTF_8)));
        properties.getServiceIdentity().setTokenTtl(Duration.ofSeconds(60));
        ServiceIdentityTokenProvider tokens = new ServiceIdentityTokenProvider(
                properties, Clock.fixed(NOW, ZoneOffset.UTC));

        String serverName = InProcessServerBuilder.generateName();
        server = InProcessServerBuilder.forName(serverName)
                .directExecutor()
                .addService(ServerInterceptors.intercept(new MockIdentityRpc(), captureAuthorization()))
                .build()
                .start();
        channel = InProcessChannelBuilder.forName(serverName).directExecutor().build();
        UniversityIdentityServiceGrpc.UniversityIdentityServiceBlockingStub stub =
                UniversityIdentityServiceGrpc.newBlockingStub(channel)
                        .withInterceptors(new ServiceIdentityClientInterceptor(tokens));
        adapter = new UniversityIdentityGrpcAdapter(stub, properties);
    }

    @AfterEach
    void tearDown() {
        channel.shutdownNow();
        server.shutdownNow();
    }

    @Test
    void mapsVersionedMockContractAndAttachesServiceIdentity() {
        UniversityIdentityPort.ExternalLoginStart start = adapter.start(
                new UniversityIdentityPort.StartExternalLoginCommand(
                        "state-123", URI.create("http://localhost:8081/api/v1/auth/mirea/callback")));
        var verified = adapter.complete(new UniversityIdentityPort.CompleteExternalLoginCommand(
                "one-time-code",
                "state-123",
                URI.create("http://localhost:8081/api/v1/auth/mirea/callback")));
        var profile = adapter.getProfile(new UniversityIdentityPort.GetExternalProfileQuery(
                verified.profileReference(), verified.issuer(), verified.externalSubject()));

        assertThat(start.authorizationUrl()).isEqualTo("http://localhost:8082/mock/sso/authorize?request=mock");
        assertThat(start.expiresAt()).isEqualTo(NOW.plusSeconds(120));
        assertThat(verified.source()).isEqualTo(IdentitySource.MOCK);
        assertThat(verified.issuer()).isEqualTo("mock.identity.unibio.local");
        assertThat(profile.source()).isEqualTo(IdentitySource.MOCK);
        assertThat(profile.displayName()).isEqualTo("Mock Student");
        assertThat(authorization.get()).startsWith("Bearer eyJ");
    }

    private ServerInterceptor captureAuthorization() {
        return new ServerInterceptor() {
            @Override
            public <ReqT, RespT> ServerCall.Listener<ReqT> interceptCall(
                    ServerCall<ReqT, RespT> call,
                    Metadata headers,
                    ServerCallHandler<ReqT, RespT> next) {
                authorization.set(headers.get(AUTHORIZATION));
                return next.startCall(call, headers);
            }
        };
    }

    @Test
    void explicitNonSuccessStatesAndUnsupportedRealSourceNeverBecomeAuthenticated() {
        for (var state : new String[] {"CHALLENGE_REQUIRED", "REQUIRED_ACTION", "FAILED"}) {
            var outcome = adapter.login("reference", "browser", state, "fixture");
            assertThat(outcome.status().name()).isEqualTo(state);
            assertThat(outcome.identity()).isNull();
        }
        for (var state : new String[] {"UNSPECIFIED", "PULSE", "MISSING_REF", "AMBIGUOUS", "UNKNOWN"}) {
            assertThatThrownBy(() -> adapter.login("reference", "browser", state, "fixture"))
                    .isInstanceOf(ExternalAuthenticationException.class);
        }
    }

    @Test
    void pulseRequiresExplicitModeFixedNamespaceAndNeverClaimsFreshMfa() {
        assertThatThrownBy(() -> adapter.login("reference", "browser", "PULSE_VALID", "fixture"))
                .isInstanceOf(ExternalAuthenticationException.class);
        properties.setAuthMode("pulse");
        var result = adapter.login("reference", "browser", "PULSE_VALID", "fixture");
        assertThat(result.identity().source()).isEqualTo(IdentitySource.PULSE);
        assertThat(result.identity().issuer()).isEqualTo("urn:unibio:provider:pulse");
        assertThat(result.verifiedMockMfa()).isFalse();
        for (String invalid : new String[]{"PULSE", "PULSE_FAKE_MFA", "MOCK_COLLISION"}) {
            assertThatThrownBy(() -> adapter.login("reference", "browser", invalid, "fixture"))
                    .isInstanceOf(ExternalAuthenticationException.class);
        }
    }

    private static final class MockIdentityRpc
            extends UniversityIdentityServiceGrpc.UniversityIdentityServiceImplBase {

        @Override
        public void loginWithCredentials(CredentialLoginRequest request, StreamObserver<UniversityLoginResult> out) {
            var response = UniversityLoginResult.newBuilder();
            switch (request.getLogin()) {
                case "PULSE_VALID", "PULSE_FAKE_MFA", "MOCK_COLLISION" -> response
                        .setStatus(UniversityLoginStatus.UNIVERSITY_LOGIN_STATUS_AUTHENTICATED)
                        .setIssuer("urn:unibio:provider:pulse").setExternalSubject("fixture-subject").setDisplayName("Synthetic")
                        .setPendingReference(java.util.UUID.randomUUID().toString()).setExpiresAtUnix(NOW.plusSeconds(120).getEpochSecond())
                        .setVerifiedMockMfa(request.getLogin().equals("PULSE_FAKE_MFA"))
                        .setSource(request.getLogin().equals("MOCK_COLLISION") ? UniversityIdentitySource.UNIVERSITY_IDENTITY_SOURCE_MOCK
                                : UniversityIdentitySource.UNIVERSITY_IDENTITY_SOURCE_PULSE);
                case "PULSE", "MISSING_REF" -> {
                    response.setStatus(UniversityLoginStatus.UNIVERSITY_LOGIN_STATUS_AUTHENTICATED)
                            .setIssuer("fixture").setExternalSubject("subject").setDisplayName("Synthetic");
                    if (request.getLogin().equals("PULSE")) {
                        response.setSource(UniversityIdentitySource.UNIVERSITY_IDENTITY_SOURCE_PULSE)
                                .setPendingReference(java.util.UUID.randomUUID().toString());
                    } else {
                        response.setSource(UniversityIdentitySource.UNIVERSITY_IDENTITY_SOURCE_MOCK);
                    }
                }
                case "AMBIGUOUS" -> response.setStatus(UniversityLoginStatus.UNIVERSITY_LOGIN_STATUS_REQUIRED_ACTION)
                        .setVerifiedMockMfa(true);
                case "UNKNOWN" -> response.setStatusValue(51);
                default -> response.setStatus(UniversityLoginStatus.valueOf("UNIVERSITY_LOGIN_STATUS_" + request.getLogin()));
            }
            out.onNext(response.build());
            out.onCompleted();
        }

        @Override
        public void startLogin(StartLoginRequest request, StreamObserver<StartLoginResponse> responseObserver) {
            responseObserver.onNext(StartLoginResponse.newBuilder()
                    .setAuthorizationUrl("http://localhost:8082/mock/sso/authorize?request=mock")
                    .setExpiresAtUnix(NOW.plusSeconds(120).getEpochSecond())
                    .build());
            responseObserver.onCompleted();
        }

        @Override
        public void completeLogin(
                CompleteLoginRequest request,
                StreamObserver<CompleteLoginResponse> responseObserver) {
            responseObserver.onNext(CompleteLoginResponse.newBuilder()
                    .setIssuer("mock.identity.unibio.local")
                    .setExternalSubject("mock-student-001")
                    .setProfileReference("local-profile-reference")
                    .setSource(UniversityIdentitySource.UNIVERSITY_IDENTITY_SOURCE_MOCK)
                    .build());
            responseObserver.onCompleted();
        }

        @Override
        public void getVerifiedProfile(
                GetVerifiedProfileRequest request,
                StreamObserver<GetVerifiedProfileResponse> responseObserver) {
            responseObserver.onNext(GetVerifiedProfileResponse.newBuilder()
                    .setDisplayName("Mock Student")
                    .setSource(UniversityIdentitySource.UNIVERSITY_IDENTITY_SOURCE_MOCK)
                    .build());
            responseObserver.onCompleted();
        }
    }
}
