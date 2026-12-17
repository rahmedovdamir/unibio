package com.unibio.biometric.adapter.out.rpc;

import com.unibio.biometric.application.port.EnrollmentPhotoPort;
import com.unibio.biometric.domain.Actor;
import com.unibio.biometric.domain.BiometricException;
import com.unibio.integration.grpc.contract.EnrollmentPhotoServiceGrpc;
import com.unibio.integration.grpc.contract.EnrollmentPhotoSource;
import com.unibio.integration.grpc.contract.GetEnrollmentPhotoRequest;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import java.util.concurrent.TimeUnit;
import static com.unibio.biometric.domain.BiometricException.Code.*;

@Component
@RequiredArgsConstructor
public class EnrollmentPhotoGrpcAdapter implements EnrollmentPhotoPort {
    private final EnrollmentPhotoServiceGrpc.EnrollmentPhotoServiceBlockingStub stub;
    @Override public Photo get(Actor actor) {
        try {
            var response = stub.withDeadlineAfter(25, TimeUnit.SECONDS).getEnrollmentPhoto(GetEnrollmentPhotoRequest.newBuilder()
                    .setSubjectId(actor.subjectId().toString()).setUniversityIssuer(actor.universityIssuer())
                    .setExternalSubject(actor.externalSubject()).build());
            if (!actor.subjectId().toString().equals(response.getSubjectId())) throw new BiometricException(SOURCE_MISMATCH);
            String source = switch (response.getSource()) {
                case ENROLLMENT_PHOTO_SOURCE_MOCK -> "MOCK";
                case ENROLLMENT_PHOTO_SOURCE_PULSE -> "PULSE";
                default -> throw new BiometricException(SOURCE_MISMATCH);
            };
            if (!actor.source().equals(source)) throw new BiometricException(SOURCE_MISMATCH);
            return new Photo(response.getImage().toByteArray(), source);
        } catch (StatusRuntimeException exception) {
            if (exception.getStatus().getCode() == Status.Code.NOT_FOUND
                    || exception.getStatus().getCode() == Status.Code.UNIMPLEMENTED) throw new BiometricException(PHOTO_UNAVAILABLE);
            throw new BiometricException(DEPENDENCY_UNAVAILABLE);
        }
    }
}
