package com.unibio.integration.adapter.in.grpc;

import com.google.protobuf.ByteString;
import com.unibio.integration.adapter.out.upstream.pulse.PulseHttpLoginFlow;
import com.unibio.integration.application.port.out.ExternalSessionRepository;
import com.unibio.integration.application.service.PulseCredentialLoginService;
import com.unibio.integration.grpc.contract.*;
import io.grpc.Status;
import io.grpc.stub.StreamObserver;
import lombok.RequiredArgsConstructor;
import net.devh.boot.grpc.server.service.GrpcService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

import java.time.Clock;
import java.util.UUID;

@GrpcService
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "unibio.integration.identity", name = "mode", havingValue = "pulse")
public class PulseEnrollmentPhotoGrpcController extends EnrollmentPhotoServiceGrpc.EnrollmentPhotoServiceImplBase {
    private final ExternalSessionRepository sessions;
    private final PulseHttpLoginFlow pulse;
    private final Clock clock;

    @Override public void getEnrollmentPhoto(GetEnrollmentPhotoRequest request, StreamObserver<GetEnrollmentPhotoResponse> observer) {
        try {
            UUID owner = UUID.fromString(request.getSubjectId());
            if (!owner.toString().equals(request.getSubjectId()) || !PulseCredentialLoginService.ISSUER.equals(request.getUniversityIssuer())) {
                throw new IllegalArgumentException();
            }
            var session = sessions.findByUserId(owner).orElseThrow(IllegalArgumentException::new);
            if (!clock.instant().isBefore(session.expiresAt())
                    || !request.getExternalSubject().equals(session.credentials().get("__pulse_user_id"))) throw new IllegalArgumentException();
            byte[] photo = pulse.enrollmentPhoto(session);
            observer.onNext(GetEnrollmentPhotoResponse.newBuilder().setSubjectId(owner.toString())
                    .setSource(EnrollmentPhotoSource.ENROLLMENT_PHOTO_SOURCE_PULSE).setImage(ByteString.copyFrom(photo)).build());
            observer.onCompleted();
        } catch (Exception unavailable) {
            observer.onError(Status.NOT_FOUND.withDescription("Authorized photo is unavailable").asRuntimeException());
        }
    }
}
