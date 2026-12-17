package com.unibio.biometric.bootstrap;

import com.unibio.biometric.application.port.BiometricRevocationLedger;
import com.unibio.biometric.domain.BiometricException;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
class BiometricLedgerHealth implements HealthIndicator {
    private final BiometricRevocationLedger ledger;

    @Override public Health health() {
        try {
            ledger.requireReady();
            return Health.up().build();
        } catch (BiometricException recovering) {
            return Health.outOfService().build();
        }
    }
}
