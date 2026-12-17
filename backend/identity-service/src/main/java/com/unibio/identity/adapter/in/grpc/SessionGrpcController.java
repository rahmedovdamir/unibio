package com.unibio.identity.adapter.in.grpc;

import com.unibio.identity.application.port.in.ResolveSessionUseCase;
import com.unibio.identity.grpc.contract.ResolveSessionRequest;
import com.unibio.identity.grpc.contract.ResolveSessionResponse;
import com.unibio.identity.grpc.contract.CheckDispatchSessionRequest;
import com.unibio.identity.grpc.contract.CheckDispatchSessionResponse;
import java.util.UUID;
import com.unibio.identity.grpc.contract.SessionServiceGrpc;
import io.grpc.Status;
import io.grpc.stub.StreamObserver;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class SessionGrpcController extends SessionServiceGrpc.SessionServiceImplBase {
    private final ResolveSessionUseCase sessions;
    private final SessionAssertionTokens tokens;

    @Override
    public void checkDispatchSession(CheckDispatchSessionRequest request,
                                     StreamObserver<CheckDispatchSessionResponse> observer) {
        try {
            var id = UUID.fromString(request.getSubjectId());
            if (!id.toString().equals(request.getSubjectId())
                    || !request.getSessionBinding().matches("[a-f0-9]{64}")) throw new IllegalArgumentException();
            observer.onNext(CheckDispatchSessionResponse.newBuilder()
                    .setActive(sessions.permitsDispatch(id, request.getSessionBinding())).build());
            observer.onCompleted();
        } catch (IllegalArgumentException invalid) {
            observer.onError(Status.INVALID_ARGUMENT.withDescription("Invalid binding").asRuntimeException());
        } catch (RuntimeException error) {
            observer.onError(Status.UNAVAILABLE.withDescription("Session check unavailable").asRuntimeException());
        }
    }

    @Override
    public void resolveSession(ResolveSessionRequest request, StreamObserver<ResolveSessionResponse> observer) {
        try {
            var actor = sessions.resolve(request.getSessionToken()).orElse(null);
            if (actor == null) {
                observer.onError(Status.UNAUTHENTICATED.withDescription("Local session is invalid").asRuntimeException());
                return;
            }
            observer.onNext(ResolveSessionResponse.newBuilder()
                    .setIdentityAssertion(tokens.issue(actor, SessionServiceIdentityInterceptor.CALLER.get())).build());
            observer.onCompleted();
        } catch (Exception exception) {
            observer.onError(Status.INTERNAL.withDescription("Session could not be resolved").asRuntimeException());
        }
    }
}
