package com.unibio.attendance.adapter.out.rpc;

import com.nimbusds.jose.jwk.source.ImmutableSecret;
import com.unibio.attendance.domain.AttendanceException;
import com.unibio.identity.grpc.contract.ResolveSessionRequest;
import com.unibio.identity.grpc.contract.ResolveSessionResponse;
import com.unibio.identity.grpc.contract.SessionServiceGrpc;
import io.grpc.Context;
import io.grpc.Status;
import io.grpc.inprocess.InProcessChannelBuilder;
import io.grpc.inprocess.InProcessServerBuilder;
import io.grpc.stub.StreamObserver;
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
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import static org.assertj.core.api.Assertions.*;

class SessionIdentityGrpcAdapterTests {
    @Test void verifiesAssertionAudienceAndLimitsAuthorizationToItsExpiry() throws Exception {
        byte[] key = new byte[32]; Instant now = Instant.parse("2026-12-16T08:00:00Z"); UUID user = UUID.randomUUID();
        var claims = JwtClaimsSet.builder().issuer("unibio-identity").subject(user.toString()).audience(List.of("attendance-service"))
                .issuedAt(now).expiresAt(now.plusSeconds(30)).claim("session_binding", "a".repeat(64))
                .claim("session_exp", now.plusSeconds(7200).getEpochSecond()).claim("source", "MOCK")
                .claim("university_issuer", "mock.issuer").claim("external_subject", "mock-subject").build();
        var signer = new NimbusJwtEncoder(new ImmutableSecret<>(key));
        var reply = new AtomicReference<>(signer.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims)).getTokenValue());
        String name = InProcessServerBuilder.generateName();
        var server = InProcessServerBuilder.forName(name).directExecutor().addService(new SessionServiceGrpc.SessionServiceImplBase() {
            @Override public void resolveSession(ResolveSessionRequest request, StreamObserver<ResolveSessionResponse> observer) {
                if (request.getSessionToken().equals("revoked")) {
                    observer.onError(Status.UNAUTHENTICATED.asRuntimeException()); return;
                }
                assertThat(Context.current().getDeadline()).isNotNull();
                observer.onNext(ResolveSessionResponse.newBuilder().setIdentityAssertion(reply.get()).build()); observer.onCompleted();
            }
        }).build().start();
        var channel = InProcessChannelBuilder.forName(name).directExecutor().build();
        try {
            var properties = new RpcProperties(); properties.setAssertionKey(Base64.getEncoder().encodeToString(key));
            var adapter = new SessionIdentityGrpcAdapter(SessionServiceGrpc.newBlockingStub(channel), properties, Clock.fixed(now, ZoneOffset.UTC));
            var actor = adapter.resolve("session").orElseThrow();
            assertThat(actor.subjectId()).isEqualTo(user);
            assertThat(actor.authorizationExpiresAt()).isEqualTo(now.plusSeconds(30));
            assertThat(adapter.resolve("revoked")).isEmpty();
            var wrongAudience = JwtClaimsSet.from(claims).audience(List.of("biometric-service")).build();
            reply.set(signer.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), wrongAudience)).getTokenValue());
            assertThatThrownBy(() -> adapter.resolve("session")).isInstanceOf(AttendanceException.class);
        } finally { channel.shutdownNow(); server.shutdownNow(); }
    }
}
