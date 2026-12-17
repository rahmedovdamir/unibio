package com.unibio.identity.adapter.out.university;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@Getter
@Setter
@ConfigurationProperties(prefix = "unibio.integration.client")
public class IntegrationGrpcClientProperties {

    private String host = "localhost";
    private int port = 9091;
    private Duration deadline = Duration.ofSeconds(5);
    private Duration credentialDeadline = Duration.ofSeconds(30);
    private String authMode = "mock";
    private final ServiceIdentity serviceIdentity = new ServiceIdentity();

    @Getter
    @Setter
    public static class ServiceIdentity {
        private String issuer = "unibio-internal";
        private String audience = "mirea-integration-service";
        private String subject = "identity-service";
        private String signingKey;
        private Duration tokenTtl = Duration.ofSeconds(60);
    }
}
