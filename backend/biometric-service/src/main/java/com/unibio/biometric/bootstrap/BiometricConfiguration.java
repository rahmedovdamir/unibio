package com.unibio.biometric.bootstrap;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import java.time.Clock;

@Configuration
class BiometricConfiguration {
    @Bean Clock clock(@Value("${biometric.mode:mock}") String mode) {
        if (!"mock".equals(mode)) throw new IllegalStateException("Only synthetic biometric consent is implemented");
        return Clock.systemUTC();
    }
}
