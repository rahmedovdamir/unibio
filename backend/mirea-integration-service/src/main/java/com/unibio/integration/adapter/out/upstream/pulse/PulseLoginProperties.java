package com.unibio.integration.adapter.out.upstream.pulse;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import java.net.URI;
import java.time.Duration;

@Getter
@Setter
@ConfigurationProperties(prefix = "unibio.integration.identity.pulse")
public class PulseLoginProperties {
    private URI pulse = URI.create("https://pulse.mirea.ru");
    private URI sso = URI.create("https://sso.mirea.ru");
    private String callbackPath = "/api/mireaauth";
    private boolean allowLoopbackHttp;
    private Duration timeout = Duration.ofSeconds(20);
}
