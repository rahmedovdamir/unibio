package com.unibio.identity.adapter.in.grpc;

import com.unibio.identity.application.port.in.ResolveSessionUseCase;
import com.unibio.identity.grpc.contract.ResolveSessionRequest;
import com.unibio.identity.grpc.contract.ResolveSessionResponse;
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
