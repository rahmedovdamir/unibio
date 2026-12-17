package com.unibio.integration.bootstrap;

import io.micrometer.common.KeyValues;
import org.springframework.context.annotation.Bean;
import org.springframework.http.server.observation.DefaultServerRequestObservationConvention;
import org.springframework.http.server.observation.ServerRequestObservationContext;
import org.springframework.http.server.observation.ServerRequestObservationConvention;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;

@Configuration
class TimeConfiguration {
    @Bean ServerRequestObservationConvention routeTemplateSpans() {
        return new DefaultServerRequestObservationConvention() {
            @Override
            public KeyValues getHighCardinalityKeyValues(ServerRequestObservationContext context) {
                // URI шаблона остаётся, фактический путь с идентификаторами не экспортируется.
                return KeyValues.empty();
            }
        };
    }


    @Bean
    Clock utcClock() {
        return Clock.systemUTC();
    }
}
