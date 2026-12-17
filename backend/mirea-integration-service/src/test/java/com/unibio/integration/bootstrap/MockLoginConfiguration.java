package com.unibio.integration.bootstrap;

import com.unibio.integration.adapter.out.upstream.mock.MockUniversityIdentityProperties;
import com.unibio.integration.application.service.MockLoginPolicy;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
class MockLoginConfiguration {
    @Bean
    MockLoginPolicy mockLoginPolicy(MockUniversityIdentityProperties properties) {
        return new MockLoginPolicy(properties.isMfaRequired(), properties.getAuthorizationCodeTtl(),
                properties.getIssuer(), properties.getExternalSubject(), properties.getDisplayName());
    }
}
