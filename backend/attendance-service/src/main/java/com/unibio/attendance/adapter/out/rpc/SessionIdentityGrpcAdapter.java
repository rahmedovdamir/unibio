package com.unibio.attendance.adapter.out.rpc;

import com.unibio.attendance.application.port.SessionIdentityPort;
import com.unibio.attendance.domain.Actor;
import com.unibio.attendance.domain.AttendanceException;
import com.unibio.identity.grpc.contract.ResolveSessionRequest;
import com.unibio.identity.grpc.contract.SessionServiceGrpc;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import static com.unibio.attendance.domain.AttendanceException.Code.DEPENDENCY_UNAVAILABLE;

@Component
public class SessionIdentityGrpcAdapter implements SessionIdentityPort {
    private final SessionServiceGrpc.SessionServiceBlockingStub stub;
    private final JwtDecoder assertions;
    public SessionIdentityGrpcAdapter(SessionServiceGrpc.SessionServiceBlockingStub stub, RpcProperties properties, Clock clock) {
        this.stub = stub;
        assertions = JwtSupport.userAssertions(properties.getAssertionKey(), clock);
    }
    @Override public Optional<Actor> resolve(String token) {
        try {
            var response = stub.withDeadlineAfter(2, TimeUnit.SECONDS)
                    .resolveSession(ResolveSessionRequest.newBuilder().setSessionToken(token).build());
            var assertion = assertions.decode(response.getIdentityAssertion());
            String binding = assertion.getClaimAsString("session_binding");
            String issuer = assertion.getClaimAsString("university_issuer"), subject = assertion.getClaimAsString("external_subject");
            if (binding == null || !binding.matches("[0-9a-f]{64}") || issuer == null || issuer.isBlank()
                    || subject == null || subject.isBlank()) throw new IllegalArgumentException();
            Instant sessionExpiry = Instant.ofEpochSecond(((Number) assertion.getClaim("session_exp")).longValue());
            Instant authorizationExpiry = sessionExpiry.isBefore(assertion.getExpiresAt()) ? sessionExpiry : assertion.getExpiresAt();
            return Optional.of(new Actor(UUID.fromString(assertion.getSubject()), binding,
                    authorizationExpiry, assertion.getClaimAsString("source"), token));
        } catch (StatusRuntimeException exception) {
            if (exception.getStatus().getCode() == Status.Code.UNAUTHENTICATED) return Optional.empty();
            throw new AttendanceException(DEPENDENCY_UNAVAILABLE);
        } catch (RuntimeException exception) { throw new AttendanceException(DEPENDENCY_UNAVAILABLE); }
    }
}
