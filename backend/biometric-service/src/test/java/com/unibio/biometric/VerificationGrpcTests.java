package com.unibio.biometric;

import com.nimbusds.jose.jwk.source.ImmutableSecret;
import com.unibio.biometric.adapter.in.grpc.VerificationGrpcController;
import com.unibio.biometric.adapter.in.grpc.VerificationServiceIdentityInterceptor;
import com.unibio.biometric.application.VerificationService;
import com.unibio.biometric.application.port.SessionIdentityPort;
import com.unibio.biometric.domain.Actor;
import com.unibio.biometric.domain.BiometricException;
import com.unibio.verification.grpc.contract.ConsumeGrantRequest;
import com.unibio.verification.grpc.contract.CreateChallengeRequest;
import com.unibio.verification.grpc.contract.VerificationServiceGrpc;
import io.grpc.ManagedChannel;
import io.grpc.Metadata;
import io.grpc.Server;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.inprocess.InProcessChannelBuilder;
import io.grpc.inprocess.InProcessServerBuilder;
import io.grpc.stub.MetadataUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class VerificationGrpcTests {
    private static final String KEY = "bG9jYWwtYmlvbWV0cmljLXNlcnZpY2UtaWRlbnRpdHkta2V5LTMyLWJ5dGVz";
    private static final Instant NOW = Instant.parse("2026-12-17T08:00:00Z");
    private static final String SESSION = "s".repeat(43), DIGEST = "d".repeat(43);
    private static final Actor ACTOR = new Actor(UUID.randomUUID(), "a".repeat(64), NOW.plusSeconds(30), "mock.issuer", "mock-subject", "MOCK");
    private final VerificationService service = mock(VerificationService.class);
    private final SessionIdentityPort identity = mock(SessionIdentityPort.class);
    private Server server;
    private ManagedChannel channel;

    @BeforeEach void setup() throws Exception {
        String name = InProcessServerBuilder.generateName();
        server = InProcessServerBuilder.forName(name).directExecutor()
                .addService(new VerificationGrpcController(service, identity, null))
                .intercept(new VerificationServiceIdentityInterceptor(KEY,
                        VerificationServiceIdentityInterceptor.MOCK_AUTHORIZER_KEY, false, Clock.fixed(NOW, ZoneOffset.UTC))).build().start();
        channel = InProcessChannelBuilder.forName(name).directExecutor().build();
        when(identity.resolve(SESSION)).thenReturn(Optional.of(ACTOR));
    }
    @AfterEach void close() { channel.shutdownNow(); server.shutdownNow(); }

    @Test void attendanceCanCreateAndConsumeWithFreshlyResolvedSession() {
        var caller = caller(token("attendance-service", "biometric-service", "unibio-internal", NOW.minusSeconds(1), NOW.plusSeconds(30), KEY));
        UUID operation = UUID.randomUUID(), verification = UUID.randomUUID();
        var request = request(operation);
        when(service.create(ACTOR, operation, DIGEST, NOW.plusSeconds(60))).thenReturn(
                new VerificationService.View(verification, "WAITING_CAPTURE", NOW.plusSeconds(60), 5, "c".repeat(43), null, null, null, "MOCK"));
        var response = caller.createChallenge(request);
        assertThat(response.getVerificationId()).isEqualTo(verification.toString());
        assertThat(response.getChallenge()).hasSize(43);
        when(service.consume(ACTOR, verification, "g".repeat(43), operation, DIGEST))
                .thenReturn(new VerificationService.Dispatch("signed-dispatch", NOW.plusSeconds(15)));
        var consumed = caller.consumeGrant(ConsumeGrantRequest.newBuilder().setSessionToken(SESSION)
                .setVerificationId(verification.toString()).setGrantRef("g".repeat(43))
                .setOperationId(operation.toString()).setOperationDigest(DIGEST).build());
        assertThat(consumed.getDispatchAssertion()).isEqualTo("signed-dispatch");
        verify(identity, times(2)).resolve(SESSION);
    }

    @Test void missingForgedExpiredAndWrongAudienceTokensCannotReachUseCase() {
        assertStatus(() -> VerificationServiceGrpc.newBlockingStub(channel).createChallenge(request(UUID.randomUUID())), Status.Code.UNAUTHENTICATED);
        for (String token : List.of(
                "garbage",
                token("attendance-service", "other-service", "unibio-internal", NOW.minusSeconds(1), NOW.plusSeconds(30), KEY),
                token("attendance-service", "biometric-service", "other-issuer", NOW.minusSeconds(1), NOW.plusSeconds(30), KEY),
                token("attendance-service", "biometric-service", "unibio-internal", NOW.minusSeconds(30), NOW, KEY),
                token("attendance-service", "biometric-service", "unibio-internal", NOW.plusSeconds(1), NOW.plusSeconds(30), KEY),
                token("attendance-service", "biometric-service", "unibio-internal", NOW, NOW.plusSeconds(61), KEY),
                token("attendance-service", "biometric-service", "unibio-internal", NOW, NOW.plusSeconds(30), Base64.getEncoder().encodeToString(new byte[32])))) {
            assertStatus(() -> caller(token).createChallenge(request(UUID.randomUUID())), Status.Code.UNAUTHENTICATED);
        }
        verifyNoInteractions(service, identity);
    }

    @Test void anotherServiceAndDuplicateAuthorizationAreDenied() {
        String token = token("identity-service", "biometric-service", "unibio-internal", NOW, NOW.plusSeconds(30), KEY);
        assertStatus(() -> caller(token).createChallenge(request(UUID.randomUUID())), Status.Code.PERMISSION_DENIED);
        var metadata = new Metadata();
        var key = Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER);
        metadata.put(key, "Bearer " + token); metadata.put(key, "Bearer " + token);
        var duplicate = VerificationServiceGrpc.newBlockingStub(channel).withInterceptors(MetadataUtils.newAttachHeadersInterceptor(metadata));
        assertStatus(() -> duplicate.createChallenge(request(UUID.randomUUID())), Status.Code.UNAUTHENTICATED);
        verifyNoInteractions(service, identity);
    }

    @Test void revokedSessionAndInvalidSessionFormatCannotCreateVerification() {
        var caller = caller(token("attendance-service", "biometric-service", "unibio-internal", NOW, NOW.plusSeconds(30), KEY));
        when(identity.resolve(SESSION)).thenReturn(Optional.empty());
        assertStatus(() -> caller.createChallenge(request(UUID.randomUUID())), Status.Code.UNAUTHENTICATED);
        assertStatus(() -> caller.createChallenge(request(UUID.randomUUID()).toBuilder().setSessionToken("invalid").build()), Status.Code.UNAUTHENTICATED);
        verifyNoInteractions(service);
        verify(identity, times(1)).resolve(any());
    }

    @Test void errorsExposeOnlyStableCodes() {
        var caller = caller(token("attendance-service", "biometric-service", "unibio-internal", NOW, NOW.plusSeconds(30), KEY));
        when(service.create(any(), any(), any(), any())).thenThrow(new BiometricException(BiometricException.Code.NO_CONSENT));
        assertStatus(() -> caller.createChallenge(request(UUID.randomUUID())), Status.Code.PERMISSION_DENIED);
        doThrow(new IllegalStateException("private upstream details")).when(service).create(any(), any(), any(), any());
        assertThatThrownBy(() -> caller.createChallenge(request(UUID.randomUUID())))
                .isInstanceOf(StatusRuntimeException.class).hasMessage("INTERNAL: INTERNAL_ERROR");
    }

    @Test void finalAuthorizationRequiresSeparateIdentityAndANonRevokedSession() {
        var request = com.unibio.verification.grpc.contract.AuthorizeDispatchRequest.newBuilder()
                .setSubjectId(UUID.randomUUID().toString()).setVerificationId(UUID.randomUUID().toString())
                .setOperationId(UUID.randomUUID().toString()).setOperationDigest(DIGEST).setSessionBinding("a".repeat(64))
                .setTemplateVersionId(UUID.randomUUID().toString()).setConsentId(UUID.randomUUID().toString())
                .setEnvironment("mock").build();
        var attendance = token("attendance-service", "biometric-service", "unibio-internal", NOW, NOW.plusSeconds(30), KEY);
        assertStatus(() -> caller(attendance).authorizeDispatch(request), Status.Code.UNAUTHENTICATED);
        var authKey = VerificationServiceIdentityInterceptor.MOCK_AUTHORIZER_KEY;
        var wrongPurpose = token("mirea-integration-service", "biometric-dispatch", "unibio-internal",
                NOW, NOW.plusSeconds(30), authKey);
        assertStatus(() -> caller(wrongPurpose).authorizeDispatch(request), Status.Code.UNAUTHENTICATED);
        var encoder = new NimbusJwtEncoder(new ImmutableSecret<>(Base64.getDecoder().decode(authKey)));
        String correct = encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(),
                JwtClaimsSet.builder().issuer("unibio-internal").subject("mirea-integration-service")
                        .audience(List.of("biometric-dispatch")).issuedAt(NOW).expiresAt(NOW.plusSeconds(30))
                        .claim("purpose", "attendance.finalize").build())).getTokenValue();
        assertStatus(() -> caller(correct).authorizeDispatch(request), Status.Code.UNAUTHENTICATED);
        verifyNoInteractions(service);
        when(identity.permitsDispatch(UUID.fromString(request.getSubjectId()), request.getSessionBinding())).thenReturn(true);
        assertThat(caller(correct).authorizeDispatch(request).getAuthorized()).isTrue();
        verify(service).authorizeDispatch(any());
        assertStatus(() -> caller(correct).createChallenge(request(UUID.randomUUID())), Status.Code.UNAUTHENTICATED);
    }

    @Test void dispatchTraceMetadataIsNarrowAndDuplicateOrInvalidValuesAreIgnored() {
        var headers = new Metadata();
        var key = Metadata.Key.of("traceparent", Metadata.ASCII_STRING_MARSHALLER);
        var valid = "00-aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa-bbbbbbbbbbbbbbbb-01";
        headers.put(key, valid);
        headers.put(Metadata.Key.of("baggage", Metadata.ASCII_STRING_MARSHALLER), "secret=synthetic");
        assertThat(VerificationServiceIdentityInterceptor.traceparent(headers)).isEqualTo(valid);
        headers.put(key, valid);
        assertThat(VerificationServiceIdentityInterceptor.traceparent(headers)).isNull();
        for (String invalid : List.of("00-" + "0".repeat(32) + "-bbbbbbbbbbbbbbbb-01", "synthetic-password", valid + "-extra")) {
            headers.discardAll(key);
            headers.put(key, invalid);
            assertThat(VerificationServiceIdentityInterceptor.traceparent(headers)).isNull();
        }
    }

    private static CreateChallengeRequest request(UUID operation) {
        return CreateChallengeRequest.newBuilder().setSessionToken(SESSION).setOperationId(operation.toString())
                .setOperationDigest(DIGEST).setExpiresAtUnix(NOW.plusSeconds(60).getEpochSecond()).build();
    }
    private VerificationServiceGrpc.VerificationServiceBlockingStub caller(String token) {
        var metadata = new Metadata();
        metadata.put(Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER), "Bearer " + token);
        return VerificationServiceGrpc.newBlockingStub(channel).withInterceptors(MetadataUtils.newAttachHeadersInterceptor(metadata));
    }
    private static String token(String subject, String audience, String issuer, Instant issued, Instant expires, String key) {
        var encoder = new NimbusJwtEncoder(new ImmutableSecret<>(Base64.getDecoder().decode(key)));
        var claims = JwtClaimsSet.builder().issuer(issuer).subject(subject).audience(List.of(audience)).issuedAt(issued).expiresAt(expires).build();
        return encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims)).getTokenValue();
    }
    private static void assertStatus(org.assertj.core.api.ThrowableAssert.ThrowingCallable operation, Status.Code code) {
        assertThatThrownBy(operation).isInstanceOfSatisfying(StatusRuntimeException.class,
                exception -> assertThat(exception.getStatus().getCode()).isEqualTo(code));
    }
}
