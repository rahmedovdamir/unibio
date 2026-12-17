package com.unibio.biometric.application;

import com.unibio.biometric.application.port.EnrollmentJobStore;
import com.unibio.biometric.application.port.OutboxRecoveryPort;
import com.unibio.biometric.domain.Actor;
import com.unibio.biometric.domain.BiometricException;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.util.UUID;

import static com.unibio.biometric.domain.BiometricException.Code.IDEMPOTENCY_CONFLICT;

@Service
@RequiredArgsConstructor
@ConditionalOnProperty(name = "biometric.operator-redrive-enabled", havingValue = "true")
public class OperationalRedrive {
    private final EnrollmentJobStore jobs;
    private final OutboxRecoveryPort outbox;
    private final ConsentDocument consent;
    private final Clock clock;

    public void job(Actor actor, UUID batchId, UUID jobId) {
        OperatorAccess.requireMockAdmin(actor, clock.instant());
        if (!jobs.redrive(actor.subjectId(), batchId, jobId, ConsentDocument.VERSION, consent.hash())) {
            throw new BiometricException(IDEMPOTENCY_CONFLICT);
        }
    }

    public void event(Actor actor, UUID id) {
        OperatorAccess.requireMockAdmin(actor, clock.instant());
        if (!outbox.redrive(id, actor.subjectId(), clock.instant())) throw new BiometricException(IDEMPOTENCY_CONFLICT);
    }
}
