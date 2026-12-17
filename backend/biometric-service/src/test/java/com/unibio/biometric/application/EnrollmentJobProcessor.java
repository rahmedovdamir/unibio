package com.unibio.biometric.application;

import com.unibio.biometric.application.port.BiometricEnginePort;
import com.unibio.biometric.application.port.EnrollmentJobStore;
import com.unibio.biometric.application.port.TemplateCipher;
import com.unibio.biometric.application.port.TestEnrollmentImagePort;
import com.unibio.biometric.domain.BiometricException;
import com.unibio.biometric.domain.Template;
import lombok.RequiredArgsConstructor;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.util.Arrays;
import java.util.UUID;

import static com.unibio.biometric.domain.BiometricException.Code.DEPENDENCY_UNAVAILABLE;

@Service
@RequiredArgsConstructor
@Slf4j
public class EnrollmentJobProcessor {
    private final EnrollmentJobStore jobs;
    private final BiometricEnginePort engine;
    private final TestEnrollmentImagePort images;
    private final TemplateCipher cipher;
    private final ConsentDocument consent;
    private final Clock clock;
    private final ObservationRegistry observations;

    public void process(EnrollmentJobStore.Job job) {
        var observation = Observation.start("unibio.biometric.batch.process", observations);
        try (var scope = observation.openScope()) {
            observation.lowCardinalityKeyValue("outcome", processCandidate(job));
        } catch (RuntimeException error) {
            // При сбое сохранения retry lease истечёт. Не пробрасываем детали SQL в span или scheduler.
            observation.lowCardinalityKeyValue("outcome", "error");
            log.warn("Не удалось сохранить результат batch worker: type={}", error.getClass().getSimpleName());
        } finally {
            observation.stop();
        }
    }

    private String processCandidate(EnrollmentJobStore.Job job) {
        try {
            String hash = consent.hash();
            UUID owner = jobs.eligibleSubject(job, ConsentDocument.VERSION, hash, clock.instant());
            if (owner == null) {
                jobs.fail(job, "CANCELLED", clock.instant());
                return "cancelled";
            }
            var model = engine.modelInfo();
            if (!"MOCK".equals(model.source()) || !job.modelVersion().equals(model.modelVersion())) {
                jobs.fail(job, "NEEDS_REENROLLMENT", clock.instant());
                return "needs_reenrollment";
            }
            var extracted = engine.extract(images.fixture(), model.modelVersion());
            var vector = extracted.embedding();
            try {
                CaptureVerifier.requireTemplate(extracted, model.modelVersion(), model.source(), model.dimension());
                var version = UUID.randomUUID();
                var encrypted = cipher.encrypt(owner, version, job.consentId(), model.modelVersion(), model.source(), vector);
                var now = clock.instant();
                // Рабочий процесс не может поставить ACTIVE или выпустить challenge / grant.
                var candidate = new Template(version, job.profileId(), job.consentId(), model.modelVersion(), model.padModelVersion(),
                        model.dimension(), model.source(), encrypted, "PENDING_CONFIRMATION", now.plusSeconds(900));
                if (jobs.stage(job, candidate, ConsentDocument.VERSION, hash)) return "staged";
                jobs.fail(job, "CANCELLED", clock.instant());
                return "cancelled";
            } finally { Arrays.fill(vector, 0); }
        } catch (BiometricException error) {
            boolean retry = error.code() == DEPENDENCY_UNAVAILABLE;
            jobs.fail(job, retry ? "RETRY_WAIT" : "NEEDS_REENROLLMENT", clock.instant());
            return retry ? "retry" : "needs_reenrollment";
        } catch (RuntimeException error) {
            log.warn("Ошибка synthetic batch worker: type={}", error.getClass().getSimpleName());
            jobs.fail(job, "RETRY_WAIT", clock.instant());
            return "retry";
        }
    }
}
