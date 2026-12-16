package com.unibio.integration.adapter.in.grpc.security;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@Getter
@Setter
@ConfigurationProperties(prefix = "unibio.integration.grpc")
public class GrpcSecurityProperties {

    private final ServiceIdentity serviceIdentity = new ServiceIdentity();
    private final DispatchAssertion dispatchAssertion = new DispatchAssertion();

    @Getter
    @Setter
    public static class ServiceIdentity {
        private String issuer;
        private String audience;
        private String subject;
        private String identitySubject = "identity-service";
        private String signingKey;
        private Duration maxTokenTtl = Duration.ofMinutes(5);
    }

    @Getter
    @Setter
    public static class DispatchAssertion {
        private String environment = "mock";
        private String issuer;
        private String audience;
        private String signingKey;
        private Duration maxTokenTtl = Duration.ofSeconds(60);
    }
}
