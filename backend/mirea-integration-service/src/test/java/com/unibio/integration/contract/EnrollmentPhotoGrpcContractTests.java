package com.unibio.integration.contract;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unibio.integration.application.port.out.MockBindingRepository;
import com.unibio.integration.adapter.in.grpc.EnrollmentPhotoGrpcController;
import com.unibio.integration.adapter.in.grpc.security.*;
import com.unibio.integration.adapter.out.upstream.mock.MockUniversityIdentityProperties;
import com.unibio.integration.grpc.contract.EnrollmentPhotoServiceGrpc;
import com.unibio.integration.grpc.contract.EnrollmentPhotoSource;
import com.unibio.integration.grpc.contract.GetEnrollmentPhotoRequest;
import io.grpc.Metadata;
import io.grpc.ServerInterceptors;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.inprocess.InProcessChannelBuilder;
import io.grpc.inprocess.InProcessServerBuilder;
import io.grpc.stub.MetadataUtils;
import org.junit.jupiter.api.Test;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import javax.imageio.ImageIO;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;

class EnrollmentPhotoGrpcContractTests {
    @Test void onlyBiometricCanReceiveBoundSyntheticFixture() throws Exception {
        byte[] key = "photo-contract-service-key-32-bytes".getBytes(StandardCharsets.UTF_8);
        var properties = new GrpcSecurityProperties();
        properties.getServiceIdentity().setIssuer("unibio-internal");
        properties.getServiceIdentity().setAudience("mirea-integration-service");
        properties.getServiceIdentity().setSubject("attendance-service");
        properties.getServiceIdentity().setSigningKey(Base64.getEncoder().encodeToString(key));
        var security = new ServiceIdentityInterceptor(new ServiceIdentityVerifier(properties, Clock.systemUTC()));
        var identity = new MockUniversityIdentityProperties();
        var bindings = org.mockito.Mockito.mock(MockBindingRepository.class);
        var controller = new EnrollmentPhotoGrpcController(identity, bindings);
        String name = InProcessServerBuilder.generateName();
        var server = InProcessServerBuilder.forName(name).directExecutor().addService(ServerInterceptors.intercept(controller, security)).build().start();
        var channel = InProcessChannelBuilder.forName(name).directExecutor().build();
        try {
            var request = GetEnrollmentPhotoRequest.newBuilder().setSubjectId(UUID.randomUUID().toString())
                    .setUniversityIssuer(identity.getIssuer()).setExternalSubject(identity.getExternalSubject()).build();
            var stub = EnrollmentPhotoServiceGrpc.newBlockingStub(channel);
            rejected(Status.Code.UNAUTHENTICATED, () -> stub.getEnrollmentPhoto(request));
            var identityHeaders = headers(key, "identity-service");
            rejected(Status.Code.PERMISSION_DENIED, () -> stub.withInterceptors(MetadataUtils.newAttachHeadersInterceptor(
                    identityHeaders)).getEnrollmentPhoto(request));
            var biometric = stub.withInterceptors(MetadataUtils.newAttachHeadersInterceptor(headers(key, "biometric-service")));
            rejected(Status.Code.NOT_FOUND, () -> biometric.getEnrollmentPhoto(request));
            org.mockito.Mockito.when(bindings.hasCurrentBinding(UUID.fromString(request.getSubjectId()),
                    identity.getIssuer(), identity.getExternalSubject())).thenReturn(true);
            rejected(Status.Code.NOT_FOUND, () -> biometric.getEnrollmentPhoto(
                    request.toBuilder().setSubjectId(UUID.randomUUID().toString()).build()));
            var response = biometric.getEnrollmentPhoto(request);
            assertThat(response.getSubjectId()).isEqualTo(request.getSubjectId());
            assertThat(response.getSource()).isEqualTo(EnrollmentPhotoSource.ENROLLMENT_PHOTO_SOURCE_MOCK);
            var image = ImageIO.read(new ByteArrayInputStream(response.getImage().toByteArray()));
            var digest = MessageDigest.getInstance("SHA-256");
            for (int y = 0; y < 64; y++) for (int x = 0; x < 64; x++) {
                int rgb = image.getRGB(x, y);
                digest.update((byte) (rgb >> 16)); digest.update((byte) (rgb >> 8)); digest.update((byte) rgb);
            }
            assertThat(HexFormat.of().formatHex(digest.digest())).isEqualTo("af61a9742193fc05eac4013cf467170ad5e7cff0bde5e0c682335120fe2569a7");
            rejected(Status.Code.NOT_FOUND, () -> biometric.getEnrollmentPhoto(request.toBuilder().setExternalSubject("another-account").build()));
        } finally { channel.shutdownNow(); server.shutdownNow(); }
    }
    private static Metadata headers(byte[] key, String subject) throws Exception {
        var mapper = new ObjectMapper(); long now = Instant.now().getEpochSecond();
        var encoder = Base64.getUrlEncoder().withoutPadding();
        String header = encoder.encodeToString(mapper.writeValueAsBytes(Map.of("alg", "HS256")));
        String payload = encoder.encodeToString(mapper.writeValueAsBytes(Map.of("iss", "unibio-internal", "aud", "mirea-integration-service",
                "sub", subject, "iat", now, "exp", now + 60)));
        String content = header + "." + payload;
        var mac = Mac.getInstance("HmacSHA256"); mac.init(new SecretKeySpec(key, "HmacSHA256"));
        var metadata = new Metadata();
        metadata.put(Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER), "Bearer " + content + "."
                + encoder.encodeToString(mac.doFinal(content.getBytes(StandardCharsets.US_ASCII))));
        return metadata;
    }
    private static void rejected(Status.Code code, Runnable action) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(StatusRuntimeException.class,
                error -> assertThat(error.getStatus().getCode()).isEqualTo(code));
    }
}
