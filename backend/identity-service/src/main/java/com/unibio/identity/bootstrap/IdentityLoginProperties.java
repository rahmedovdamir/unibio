package com.unibio.identity.bootstrap;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

@Getter
@Setter
@ConfigurationProperties(prefix = "unibio.identity.login")
public class IdentityLoginProperties {

    private URI redirectUri = URI.create("http://localhost:8081/api/v1/auth/mirea/callback");
    private URI frontendSuccessUri = URI.create("http://localhost:3000/login?status=success");
    private List<URI> allowedAuthorizationEndpoints = new ArrayList<>(List.of(
            URI.create("http://localhost:8082/mock/sso/authorize")));
    private Duration attemptTtl = Duration.ofMinutes(5);
}
