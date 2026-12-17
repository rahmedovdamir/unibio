package com.unibio.biometric.bootstrap;

import com.unibio.biometric.application.port.BiometricRepository;
import com.unibio.biometric.application.port.BiometricRevocationLedger;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class BiometricLedgerRecovery implements ApplicationRunner {
    private final BiometricRevocationLedger ledger;
    private final BiometricRepository profiles;

    @Override public void run(ApplicationArguments arguments) {
        replay();
    }

    public void replay() {
        if (!ledger.enabled()) return;
        ledger.closeGate();
        for (var profileId : ledger.profiles().stream().sorted().toList()) profiles.replayRevocations(profileId);
        ledger.openGate();
    }
}
