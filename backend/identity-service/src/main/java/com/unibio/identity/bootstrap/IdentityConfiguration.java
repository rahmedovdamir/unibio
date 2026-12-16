package com.unibio.identity.bootstrap;

import com.unibio.identity.application.service.LoginFlowPolicy;
import com.unibio.identity.application.service.SessionPolicy;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;
import java.util.Set;

@Configuration
class IdentityConfiguration {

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
