package com.unibio.biometric;

import com.unibio.biometric.application.BiometricLifecycleService;
import com.unibio.biometric.application.ConsentDocument;
import com.unibio.biometric.application.VerificationService;
import com.unibio.biometric.application.port.EnrollmentPhotoPort;
import com.unibio.biometric.application.port.SessionIdentityPort;
import com.unibio.biometric.domain.Actor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@SpringBootTest
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named = "ENGINE_TEST_PORT", matches = ".+")
class EngineEnrollmentContractTests {
    @DynamicPropertySource static void properties(DynamicPropertyRegistry registry) {
        registry.add("biometric.rpc.engine.port", () -> System.getenv("ENGINE_TEST_PORT"));
    }
    @Autowired BiometricLifecycleService lifecycle;
    @Autowired VerificationService verifications;
    @Autowired ConsentDocument document;
    @MockitoBean EnrollmentPhotoPort photos;
    @MockitoBean SessionIdentityPort identity;
    @Test void realPythonEngineConfirmsBoundEnrollment() throws Exception {
        Path directory = Path.of(System.getenv("ENGINE_FIXTURE_DIR"));
        byte[] reference = Files.readAllBytes(directory.resolve("frame-0.png"));
        var actor = new Actor(UUID.randomUUID(), "e".repeat(64), Instant.now().plusSeconds(3600), "mock.issuer", "mock-subject", "MOCK");
        when(photos.get(any())).thenReturn(new EnrollmentPhotoPort.Photo(reference, "MOCK"));
        lifecycle.grant(actor, true, ConsentDocument.VERSION, document.hash());
        var enrollment = lifecycle.start(actor, "real-engine");
        assertThat(enrollment.state()).isEqualTo("PENDING_CONFIRMATION");
        var capture = lifecycle.capture(actor, enrollment.id(), enrollment.challenge(), List.of(reference,
                Files.readAllBytes(directory.resolve("frame-1.png")), Files.readAllBytes(directory.resolve("frame-2.png"))));
        assertThat(capture.state()).isEqualTo("ACTIVE");
        assertThat(lifecycle.status(actor).activeVersionId()).isNotNull();
        UUID operation = UUID.randomUUID();
        var verification = verifications.create(actor, operation, "d".repeat(43), Instant.now().plusSeconds(60));
        var verified = verifications.capture(actor, verification.id(), verification.challenge(), List.of(reference,
                Files.readAllBytes(directory.resolve("frame-1.png")), Files.readAllBytes(directory.resolve("frame-2.png"))));
        assertThat(verified.state()).isEqualTo("VERIFIED");
        assertThat(verifications.consume(actor, verified.id(), verified.grantRef(), operation, "d".repeat(43)).assertion()).isNotBlank();
        lifecycle.delete(actor);
        assertThat(lifecycle.status(actor).state()).isEqualTo("NOT_REGISTERED");
    }
}
