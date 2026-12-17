package com.unibio.biometric.adapter.in.grpc;

import com.unibio.biometric.application.VerificationService;
import com.unibio.biometric.application.port.SessionIdentityPort;
import com.unibio.biometric.domain.Actor;
import com.unibio.biometric.domain.BiometricException;
import com.unibio.verification.grpc.contract.ChallengeResponse;
import com.unibio.verification.grpc.contract.AuthorizeDispatchRequest;
import com.unibio.verification.grpc.contract.AuthorizeDispatchResponse;
import com.unibio.verification.grpc.contract.ConsumeGrantRequest;
import com.unibio.verification.grpc.contract.ConsumeGrantResponse;
import com.unibio.verification.grpc.contract.CreateChallengeRequest;
import com.unibio.verification.grpc.contract.VerificationServiceGrpc;
import io.grpc.Status;
import io.grpc.stub.StreamObserver;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.propagation.TextMapGetter;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import java.util.List;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.UUID;
import java.util.function.Supplier;

@Component
public class VerificationGrpcController extends VerificationServiceGrpc.VerificationServiceImplBase {
    private final VerificationService service;
    private final SessionIdentityPort identity;
    private final Tracer tracer;
    private static final TextMapGetter<String> ONLY_TRACEPARENT = new TextMapGetter<>() {
        @Override public Iterable<String> keys(String value) { return List.of("traceparent"); }
        @Override public String get(String value, String key) { return "traceparent".equals(key) ? value : null; }
    };

    @Autowired
    public VerificationGrpcController(VerificationService service, SessionIdentityPort identity,
                                      @Value("${management.tracing.enabled:false}") boolean tracing,
                                      ObjectProvider<OpenTelemetry> telemetry) {
        this(service, identity, tracing ? telemetry.getIfAvailable(OpenTelemetry::noop)
                .getTracer("unibio.verification.grpc") : null);
    }

    public VerificationGrpcController(VerificationService service, SessionIdentityPort identity, Tracer tracer) {
        this.service = service;
        this.identity = identity;
        this.tracer = tracer;
    }

    @Override public void createChallenge(CreateChallengeRequest request, StreamObserver<ChallengeResponse> observer) {
        respond(observer, () -> {
            var result = service.create(actor(request.getSessionToken()), UUID.fromString(request.getOperationId()),
                    request.getOperationDigest(), Instant.ofEpochSecond(request.getExpiresAtUnix()));
            return ChallengeResponse.newBuilder().setVerificationId(result.id().toString()).setState(result.state())
                    .setChallenge(result.challenge() == null ? "" : result.challenge())
                    .setExpiresAtUnix(result.expiresAt().getEpochSecond()).setSource(result.source()).build();
        });
    }
    @Override public void consumeGrant(ConsumeGrantRequest request, StreamObserver<ConsumeGrantResponse> observer) {
        respond(observer, () -> {
            var result = service.consume(actor(request.getSessionToken()), UUID.fromString(request.getVerificationId()),
                    request.getGrantRef(), UUID.fromString(request.getOperationId()), request.getOperationDigest());
            return ConsumeGrantResponse.newBuilder().setDispatchAssertion(result.assertion())
                    .setExpiresAtUnix(result.expiresAt().getEpochSecond()).build();
        });
    }
    @Override public void authorizeDispatch(AuthorizeDispatchRequest request, StreamObserver<AuthorizeDispatchResponse> observer) {
        Context parent = W3CTraceContextPropagator.getInstance().extract(Context.root(),
                VerificationServiceIdentityInterceptor.DISPATCH_TRACE.get(), ONLY_TRACEPARENT);
        Span span = tracer == null ? Span.getInvalid() : tracer.spanBuilder("unibio.dispatch.authorize.server")
                .setSpanKind(SpanKind.SERVER).setParent(parent).startSpan();
        try (var scope = span.makeCurrent()) {
            respond(observer, () -> {
                try { return authorize(request); }
                catch (RuntimeException failure) {
                    span.setStatus(StatusCode.ERROR);
                    throw failure;
                }
            });
        } finally {
            span.end();
        }
    }

    private AuthorizeDispatchResponse authorize(AuthorizeDispatchRequest request) {
        var subject = uuid(request.getSubjectId());
        var intent = new VerificationService.DispatchIntent(uuid(request.getVerificationId()), subject,
                uuid(request.getOperationId()), request.getOperationDigest(), request.getSessionBinding(),
                uuid(request.getTemplateVersionId()), uuid(request.getConsentId()), request.getEnvironment());
        if (!intent.sessionBinding().matches("[a-f0-9]{64}") || !intent.digest().matches("[A-Za-z0-9_-]{43}")
                || !java.util.Set.of("mock", "pulse").contains(intent.environment())) throw new IllegalArgumentException();
        // До начала транзакции Biometric, без удержания DB lock на сетевом вызове.
        if (!identity.permitsDispatch(subject, intent.sessionBinding())) {
            throw new BiometricException(BiometricException.Code.AUTH_REQUIRED);
        }
        service.authorizeDispatch(intent);
        return AuthorizeDispatchResponse.newBuilder().setAuthorized(true).build();
    }
    private static UUID uuid(String input) {
        UUID id = UUID.fromString(input);
        if (!id.toString().equals(input)) throw new IllegalArgumentException();
        return id;
    }
    private Actor actor(String token) {
        if (!token.matches("[A-Za-z0-9_-]{43}")) throw new BiometricException(BiometricException.Code.AUTH_REQUIRED);
        return identity.resolve(token).orElseThrow(() -> new BiometricException(BiometricException.Code.AUTH_REQUIRED));
    }
    private static <T> void respond(StreamObserver<T> observer, Supplier<T> operation) {
        try { observer.onNext(operation.get()); observer.onCompleted(); }
        catch (BiometricException exception) {
            Status status = switch (exception.code()) {
                case AUTH_REQUIRED -> Status.UNAUTHENTICATED;
                case IDENTITY_SOURCE_UNSUPPORTED, NO_CONSENT -> Status.PERMISSION_DENIED;
                case NOT_FOUND -> Status.NOT_FOUND;
                case DEPENDENCY_UNAVAILABLE -> Status.UNAVAILABLE;
                case RATE_LIMITED -> Status.RESOURCE_EXHAUSTED;
                case INVALID_OPERATION, INVALID_CAPTURE, CHALLENGE_INVALID -> Status.INVALID_ARGUMENT;
                default -> Status.FAILED_PRECONDITION;
            };
            observer.onError(status.withDescription(exception.code().name()).asRuntimeException());
        } catch (IllegalArgumentException | java.time.DateTimeException exception) {
            observer.onError(Status.INVALID_ARGUMENT.withDescription("INVALID_REQUEST").asRuntimeException());
        } catch (RuntimeException exception) {
            observer.onError(Status.INTERNAL.withDescription("INTERNAL_ERROR").asRuntimeException());
        }
    }
}
