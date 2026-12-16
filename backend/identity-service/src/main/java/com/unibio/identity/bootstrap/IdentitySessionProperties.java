package com.unibio.identity.bootstrap;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@Getter
@Setter
@ConfigurationProperties(prefix = "unibio.identity.session")
public class IdentitySessionProperties {

    private Duration tokenTtl = Duration.ofHours(12);
}
