package com.unibio.integration.adapter.in.grpc;

import com.google.protobuf.ByteString;
import com.unibio.integration.application.port.out.MockBindingRepository;
import com.unibio.integration.adapter.out.upstream.mock.MockUniversityIdentityProperties;
import com.unibio.integration.grpc.contract.EnrollmentPhotoServiceGrpc;
import com.unibio.integration.grpc.contract.EnrollmentPhotoSource;
import com.unibio.integration.grpc.contract.GetEnrollmentPhotoRequest;
import com.unibio.integration.grpc.contract.GetEnrollmentPhotoResponse;
import io.grpc.Status;
import io.grpc.stub.StreamObserver;
import lombok.RequiredArgsConstructor;
import net.devh.boot.grpc.server.service.GrpcService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.UUID;

@GrpcService
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "unibio.integration.identity", name = "mode", havingValue = "mock", matchIfMissing = true)
public class EnrollmentPhotoGrpcController extends EnrollmentPhotoServiceGrpc.EnrollmentPhotoServiceImplBase {
    private final MockUniversityIdentityProperties identity;
    private final MockBindingRepository bindings;

    @Override
    public void getEnrollmentPhoto(GetEnrollmentPhotoRequest request, StreamObserver<GetEnrollmentPhotoResponse> observer) {
        try {
            UUID owner = UUID.fromString(request.getSubjectId());
            if (!owner.toString().equals(request.getSubjectId())
                    || !identity.getIssuer().equals(request.getUniversityIssuer())
                    || !identity.getExternalSubject().equals(request.getExternalSubject())
                    || !bindings.hasCurrentBinding(owner, request.getUniversityIssuer(), request.getExternalSubject())) {
                observer.onError(Status.NOT_FOUND.withDescription("Authorized photo is unavailable").asRuntimeException());
                return;
            }
            observer.onNext(GetEnrollmentPhotoResponse.newBuilder().setSubjectId(request.getSubjectId())
                    .setSource(EnrollmentPhotoSource.ENROLLMENT_PHOTO_SOURCE_MOCK).setImage(ByteString.copyFrom(syntheticPhoto())).build());
            observer.onCompleted();
        } catch (IllegalArgumentException exception) {
            observer.onError(Status.INVALID_ARGUMENT.withDescription("Photo context is invalid").asRuntimeException());
        } catch (Exception exception) {
            observer.onError(Status.INTERNAL.withDescription("Photo could not be obtained").asRuntimeException());
        }
    }

    private byte[] syntheticPhoto() throws Exception {
        byte[] seed = MessageDigest.getInstance("SHA-256")
                .digest("synthetic-fixture-v1:0:0".getBytes(StandardCharsets.UTF_8));
        BufferedImage image = new BufferedImage(64, 64, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 64; y++) {
            for (int x = 0; x < 64; x++) {
                int offset = ((y / 8) * 8 + x / 8) * 3;
                int rgb = (seed[offset % 32] & 255) << 16 | (seed[(offset + 1) % 32] & 255) << 8
                        | (seed[(offset + 2) % 32] & 255);
                image.setRGB(x, y, rgb);
            }
        }
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        ImageIO.write(image, "png", output);
        return output.toByteArray();
    }
}
