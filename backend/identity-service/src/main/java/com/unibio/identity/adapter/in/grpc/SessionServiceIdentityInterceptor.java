package com.unibio.identity.adapter.in.grpc;

import io.grpc.Metadata;
import io.grpc.Context;
import io.grpc.Contexts;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.grpc.Status;
import lombok.RequiredArgsConstructor;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class SessionServiceIdentityInterceptor implements ServerInterceptor {
    static final Context.Key<String> CALLER = Context.key("session-caller");
    private static final Metadata.Key<String> AUTHORIZATION = Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER);
    private final SessionAssertionTokens tokens;

    @Override
    public <Q, S> ServerCall.Listener<Q> interceptCall(ServerCall<Q, S> call, Metadata headers, ServerCallHandler<Q, S> next) {
        String subject;
        try {
            var values = headers.getAll(AUTHORIZATION);
            if (values == null) throw new IllegalArgumentException();
            var iterator = values.iterator();
            String value = iterator.next();
            if (iterator.hasNext()) throw new IllegalArgumentException();
            subject = tokens.caller(value);
        } catch (JwtException | IllegalArgumentException | java.util.NoSuchElementException exception) {
            call.close(Status.UNAUTHENTICATED.withDescription("Service identity is invalid"), new Metadata());
            return new ServerCall.Listener<>() {};
        }
        String method = call.getMethodDescriptor().getFullMethodName();
        boolean allowed = switch (method) {
            case "unibio.identity.v1.SessionService/CheckDispatchSession" -> "biometric-service".equals(subject);
            case "unibio.identity.v1.SessionService/ResolveSession" ->
                    "biometric-service".equals(subject) || "attendance-service".equals(subject);
            default -> false;
        };
        if (!allowed) {
            call.close(Status.PERMISSION_DENIED.withDescription("Service is not authorized"), new Metadata());
            return new ServerCall.Listener<>() {};
        }
        return Contexts.interceptCall(Context.current().withValue(CALLER, subject), call, headers, next);
    }
}
