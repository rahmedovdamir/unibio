package com.unibio.identity;

import com.nimbusds.jose.jwk.source.ImmutableSecret;
import com.nimbusds.jose.crypto.MACVerifier;
import com.nimbusds.jwt.SignedJWT;
import com.unibio.identity.adapter.in.grpc.SessionGrpcController;
import com.unibio.identity.adapter.in.grpc.SessionServiceIdentityInterceptor;
import com.unibio.identity.application.model.VerifiedIdentity;
import com.unibio.identity.application.model.VerifiedProfile;
import com.unibio.identity.application.service.MireaLoginApplicationService;
import com.unibio.identity.application.service.SessionApplicationService;
import com.unibio.identity.domain.model.IdentitySource;
import com.unibio.identity.grpc.contract.ResolveSessionRequest;
import com.unibio.identity.grpc.contract.SessionServiceGrpc;
import io.grpc.ManagedChannel;
import io.grpc.Metadata;
import io.grpc.Server;
import io.grpc.ServerInterceptors;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.inprocess.InProcessChannelBuilder;
import io.grpc.inprocess.InProcessServerBuilder;
import io.grpc.stub.MetadataUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

import java.nio.charset.StandardCharsets;
import java.util.List;
import static org.assertj.core.api.Assertions.*;

class SessionGrpcContractTests extends AbstractIdentityComponentTest {
    private static final byte[] CALLER_KEY = "local-identity-resolution-key-32-bytes".getBytes(StandardCharsets.UTF_8);
    @Autowired SessionGrpcController controller;
    @Autowired SessionServiceIdentityInterceptor security;
    @Autowired MireaLoginApplicationService login;
    @Autowired SessionApplicationService sessions;
    private Server server;
    private ManagedChannel channel;

    @BeforeEach void startServer() throws Exception {
        String name = InProcessServerBuilder.generateName();
        server = InProcessServerBuilder.forName(name).directExecutor()
                .addService(ServerInterceptors.intercept(controller, security)).build().start();
        channel = InProcessChannelBuilder.forName(name).directExecutor().build();
    }
    @AfterEach void close() { channel.shutdownNow(); server.shutdownNow(); }

    @Test void resolvesOnlyServerSessionAndReturnsAudienceBoundAssertion() throws Exception {
        var session = login.establish(new VerifiedIdentity("mock.issuer", "subject", "profile", IdentitySource.MOCK),
                new VerifiedProfile("Student", IdentitySource.MOCK));
        var response = client("biometric-service", "identity-service", 60).resolveSession(
                ResolveSessionRequest.newBuilder().setSessionToken(session.sessionToken()).build());
        var assertion = SignedJWT.parse(response.getIdentityAssertion());
        assertThat(assertion.verify(new MACVerifier("local-user-assertion-key-32-bytes".getBytes(StandardCharsets.UTF_8)))).isTrue();
        var claims = assertion.getJWTClaimsSet();
        assertThat(claims.getSubject()).isEqualTo(session.userId().toString());
        assertThat(claims.getAudience()).containsExactly("biometric-service");
        assertThat(claims.getStringListClaim("roles")).containsExactly("STUDENT");
        assertThat(claims.getStringClaim("session_binding")).hasSize(64);
        assertThat(claims.getClaim("mfa_verified_at")).isNull();
        assertThat(claims.getExpirationTime().toInstant()).isEqualTo(now.get().plusSeconds(30));
        assertThat(response.getIdentityAssertion()).doesNotContain(session.sessionToken());
        sessions.logout(session.sessionToken());
        rejected(Status.Code.UNAUTHENTICATED, () -> client("biometric-service", "identity-service", 60)
                .resolveSession(ResolveSessionRequest.newBuilder().setSessionToken(session.sessionToken()).build()));
    }

    @Test void resolvingSessionNeverRefreshesThePersistedMfaTime() throws Exception {
        var verifiedAt = now.get();
        var session = login.establish(new VerifiedIdentity("mock.issuer", "subject", "profile", IdentitySource.MOCK),
                new VerifiedProfile("Student", IdentitySource.MOCK), verifiedAt);
        now.set(verifiedAt.plusSeconds(30));
        var response = client("biometric-service", "identity-service", 60).resolveSession(
                ResolveSessionRequest.newBuilder().setSessionToken(session.sessionToken()).build());
        var claims = SignedJWT.parse(response.getIdentityAssertion()).getJWTClaimsSet();
        assertThat(claims.getIssueTime().toInstant()).isEqualTo(now.get());
        assertThat(((Number) claims.getClaim("mfa_verified_at")).longValue()).isEqualTo(verifiedAt.getEpochSecond());
    }

    @Test void rejectsMissingWrongCallerAudienceAndExcessiveLifetime() {
        var request = ResolveSessionRequest.newBuilder().setSessionToken("s".repeat(43)).build();
        rejected(Status.Code.UNAUTHENTICATED, () -> SessionServiceGrpc.newBlockingStub(channel).resolveSession(request));
        rejected(Status.Code.PERMISSION_DENIED, () -> client("other-service", "identity-service", 60).resolveSession(request));
        rejected(Status.Code.UNAUTHENTICATED, () -> client("biometric-service", "integration-service", 60).resolveSession(request));
        rejected(Status.Code.UNAUTHENTICATED, () -> client("biometric-service", "identity-service", 120).resolveSession(request));
        rejected(Status.Code.UNAUTHENTICATED, () -> client("biometric-service", "identity-service", -1).resolveSession(request));
    }

    @Test void onlyBiometricCanCheckDispatchBindingWithoutReceivingAnIdentityAssertion() {
        var session = login.establish(new VerifiedIdentity("mock.issuer", "subject", "profile", IdentitySource.MOCK),
                new VerifiedProfile("Student", IdentitySource.MOCK));
        var request = com.unibio.identity.grpc.contract.CheckDispatchSessionRequest.newBuilder()
                .setSubjectId(session.userId().toString())
                .setSessionBinding(sessions.resolve(session.sessionToken()).orElseThrow().session().tokenHash()).build();
        rejected(Status.Code.PERMISSION_DENIED, () -> client("attendance-service", "identity-service", 60).checkDispatchSession(request));
        var bio = client("biometric-service", "identity-service", 60);
        assertThat(bio.checkDispatchSession(request).getActive()).isTrue();
        assertThat(bio.checkDispatchSession(request.toBuilder().setSubjectId(java.util.UUID.randomUUID().toString()).build()).getActive()).isFalse();
        sessions.logout(session.sessionToken());
        assertThat(bio.checkDispatchSession(request).getActive()).isFalse();
    }

    @Test void attendanceReceivesItsOwnAudienceRatherThanBiometricAssertion() throws Exception {
        var session = login.establish(new VerifiedIdentity("mock.issuer", "subject", "profile", IdentitySource.MOCK),
                new VerifiedProfile("Student", IdentitySource.MOCK));
        var response = client("attendance-service", "identity-service", 60).resolveSession(
                ResolveSessionRequest.newBuilder().setSessionToken(session.sessionToken()).build());
        var assertion = SignedJWT.parse(response.getIdentityAssertion());
        assertThat(assertion.verify(new MACVerifier("local-user-assertion-key-32-bytes".getBytes(StandardCharsets.UTF_8)))).isTrue();
        assertThat(assertion.getJWTClaimsSet().getAudience()).containsExactly("attendance-service");
        assertThat(assertion.getJWTClaimsSet().getSubject()).isEqualTo(session.userId().toString());
    }

    private SessionServiceGrpc.SessionServiceBlockingStub client(String subject, String audience, int ttl) {
        var encoder = new NimbusJwtEncoder(new ImmutableSecret<>(CALLER_KEY));
        var claims = JwtClaimsSet.builder().issuer("unibio-internal").subject(subject).audience(List.of(audience))
                .issuedAt(ttl < 0 ? now.get().minusSeconds(120) : now.get())
                .expiresAt(ttl < 0 ? now.get().minusSeconds(60) : now.get().plusSeconds(ttl)).build();
        String token = encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims)).getTokenValue();
        var headers = new Metadata();
        headers.put(Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER), "Bearer " + token);
        return SessionServiceGrpc.newBlockingStub(channel).withInterceptors(MetadataUtils.newAttachHeadersInterceptor(headers));
    }
    private static void rejected(Status.Code code, Runnable action) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(StatusRuntimeException.class,
                error -> assertThat(error.getStatus().getCode()).isEqualTo(code));
    }
}
