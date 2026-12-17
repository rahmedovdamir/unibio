package com.unibio.identity.bootstrap;

import com.unibio.identity.application.service.LoginFlowPolicy;
import com.unibio.identity.application.service.SessionPolicy;
import io.micrometer.common.KeyValues;
import org.springframework.context.annotation.Bean;
import org.springframework.http.server.observation.DefaultServerRequestObservationConvention;
import org.springframework.http.server.observation.ServerRequestObservationContext;
import org.springframework.http.server.observation.ServerRequestObservationConvention;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;
import java.util.Set;

@Configuration
class IdentityConfiguration {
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

    @Bean
    LoginFlowPolicy loginFlowPolicy(IdentityLoginProperties properties) {
        return new LoginFlowPolicy(
                properties.getRedirectUri(),
                properties.getFrontendSuccessUri(),
                Set.copyOf(properties.getAllowedAuthorizationEndpoints()),
                properties.getAttemptTtl());
    }

    @Bean
    SessionPolicy sessionPolicy(IdentitySessionProperties properties) {
        return new SessionPolicy(properties.getTokenTtl());
    }
}
