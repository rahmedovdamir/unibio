package com.unibio.integration.adapter.in.grpc.security;

import com.unibio.integration.adapter.in.grpc.security.HmacJwtVerifier.TokenValidationException;
import com.unibio.integration.grpc.contract.UniversityIntegrationServiceGrpc;
import io.grpc.Metadata;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.grpc.Status;
import lombok.RequiredArgsConstructor;
import net.devh.boot.grpc.server.interceptor.GrpcGlobalServerInterceptor;
import org.springframework.stereotype.Component;

import java.util.Iterator;

@Component
@GrpcGlobalServerInterceptor
@RequiredArgsConstructor
public class ServiceIdentityInterceptor implements ServerInterceptor {

    private static final Metadata.Key<String> AUTHORIZATION = Metadata.Key.of(
            "authorization", Metadata.ASCII_STRING_MARSHALLER);
    private static final String SUBMIT_ATTENDANCE_METHOD =
            UniversityIntegrationServiceGrpc.getSubmitAttendanceMethod().getFullMethodName();

    private final ServiceIdentityVerifier serviceIdentities;

    @Override
    public <ReqT, RespT> ServerCall.Listener<ReqT> interceptCall(
            ServerCall<ReqT, RespT> call,
            Metadata headers,
            ServerCallHandler<ReqT, RespT> next) {
        if (!SUBMIT_ATTENDANCE_METHOD.equals(call.getMethodDescriptor().getFullMethodName())) {
            return next.startCall(call, headers);
        }

        String identity;
        try {
            identity = serviceIdentities.authenticate(readAuthorization(headers));
        } catch (TokenValidationException exception) {
            call.close(Status.UNAUTHENTICATED.withDescription("Требуется действительная service identity"),
                    new Metadata());
            return new ServerCall.Listener<>() {
            };
        }
        if (!serviceIdentities.isAllowed(identity)) {
            call.close(Status.PERMISSION_DENIED
                            .withDescription("Service identity не авторизована для SubmitAttendance"),
                    new Metadata());
            return new ServerCall.Listener<>() {
            };
        }
        return next.startCall(call, headers);
    }

    private String readAuthorization(Metadata headers) {
        Iterable<String> values = headers.getAll(AUTHORIZATION);
        if (values == null) {
            return null;
        }
        Iterator<String> iterator = values.iterator();
        if (!iterator.hasNext()) {
            return null;
        }
        String authorization = iterator.next();
        if (iterator.hasNext()) {
            throw new TokenValidationException();
        }
        return authorization;
    }
}
