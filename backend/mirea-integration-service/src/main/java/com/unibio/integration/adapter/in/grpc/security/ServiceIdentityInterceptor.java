package com.unibio.integration.adapter.in.grpc.security;

import com.unibio.integration.adapter.in.grpc.security.HmacJwtVerifier.TokenValidationException;
import com.unibio.integration.grpc.contract.UniversityIntegrationServiceGrpc;
import com.unibio.integration.grpc.contract.EnrollmentPhotoServiceGrpc;
import com.unibio.integration.grpc.contract.UniversityIdentityServiceGrpc;
import com.unibio.integration.grpc.contract.UniversityScheduleServiceGrpc;
import io.grpc.Metadata;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.grpc.Status;
import lombok.RequiredArgsConstructor;
import net.devh.boot.grpc.server.interceptor.GrpcGlobalServerInterceptor;
import org.springframework.stereotype.Component;

import java.util.Iterator;
import java.util.Set;

@Component
@GrpcGlobalServerInterceptor
@RequiredArgsConstructor
public class ServiceIdentityInterceptor implements ServerInterceptor {

    private static final Metadata.Key<String> AUTHORIZATION = Metadata.Key.of(
            "authorization", Metadata.ASCII_STRING_MARSHALLER);
    private static final String SUBMIT_ATTENDANCE_METHOD =
            UniversityIntegrationServiceGrpc.getSubmitAttendanceMethod().getFullMethodName();
    private static final Set<String> UNIVERSITY_IDENTITY_METHODS = Set.of(
            UniversityIdentityServiceGrpc.getLoginWithCredentialsMethod().getFullMethodName(),
            UniversityIdentityServiceGrpc.getBindExternalSessionMethod().getFullMethodName(),
            UniversityIdentityServiceGrpc.getCompleteMfaMethod().getFullMethodName(),
            UniversityIdentityServiceGrpc.getStartLoginMethod().getFullMethodName(),
            UniversityIdentityServiceGrpc.getCompleteLoginMethod().getFullMethodName(),
            UniversityIdentityServiceGrpc.getGetVerifiedProfileMethod().getFullMethodName());

    private final ServiceIdentityVerifier serviceIdentities;

    @Override
    public <ReqT, RespT> ServerCall.Listener<ReqT> interceptCall(
            ServerCall<ReqT, RespT> call,
            Metadata headers,
            ServerCallHandler<ReqT, RespT> next) {
        String method = call.getMethodDescriptor().getFullMethodName();
        boolean attendanceMethod = SUBMIT_ATTENDANCE_METHOD.equals(method)
                || UniversityIntegrationServiceGrpc.getValidateAttendanceQrMethod().getFullMethodName().equals(method)
                || UniversityScheduleServiceGrpc.getGetScheduleMethod().getFullMethodName().equals(method)
                || UniversityIntegrationServiceGrpc.getGetAttendanceResultMethod().getFullMethodName().equals(method);
        boolean identityMethod = UNIVERSITY_IDENTITY_METHODS.contains(method);
        boolean photoMethod = EnrollmentPhotoServiceGrpc.getGetEnrollmentPhotoMethod().getFullMethodName().equals(method);
        if (!attendanceMethod && !identityMethod && !photoMethod) {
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
        boolean allowed = attendanceMethod
                ? serviceIdentities.isAllowed(identity)
                : photoMethod ? serviceIdentities.isBiometricAllowed(identity) : serviceIdentities.isIdentityAllowed(identity);
        if (!allowed) {
            call.close(Status.PERMISSION_DENIED
                            .withDescription("Service identity не авторизована для вызванного RPC"),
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
