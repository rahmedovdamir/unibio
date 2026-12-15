package com.unibio.integration.adapter.out.upstream.pulse;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.net.URI;
import java.time.Duration;
import java.util.Set;

@Getter
@Setter
@ConfigurationProperties(prefix = "unibio.integration.pulse")
public class PulseProperties {

    private URI baseUrl = URI.create("https://pulse.mirea.ru");
    private Set<String> allowedHosts = Set.of(
            "pulse.mirea.ru",
            "attendance-app.mirea.ru",
            "attendance.mirea.ru",
            "att.mirea.ru");
    private Duration connectTimeout = Duration.ofSeconds(5);
    private Duration requestTimeout = Duration.ofSeconds(15);
    private String appType = "pulse-app";
    private String appVersion = "1.5.9+5157";
}

