package com.unibio.biometric.bootstrap;

import org.springframework.beans.factory.annotation.Value;
import io.micrometer.common.KeyValues;
import org.springframework.context.annotation.Bean;
import org.springframework.http.server.observation.DefaultServerRequestObservationConvention;
import org.springframework.http.server.observation.ServerRequestObservationContext;
import org.springframework.http.server.observation.ServerRequestObservationConvention;
import org.springframework.context.annotation.Configuration;
import java.time.Clock;

@Configuration
class BiometricConfiguration {
    @Bean ServerRequestObservationConvention routeTemplateSpans() {
        return new DefaultServerRequestObservationConvention() {
            @Override
            public KeyValues getHighCardinalityKeyValues(ServerRequestObservationContext context) {
                // URI шаблона остаётся, фактический путь с идентификаторами не экспортируется.
                return KeyValues.empty();
            }
        };
    }

    @Bean Clock clock(@Value("${biometric.mode:mock}") String mode) {
        if (!"mock".equals(mode)) throw new IllegalStateException("Only synthetic biometric consent is implemented");
        return Clock.systemUTC();
    }
}
