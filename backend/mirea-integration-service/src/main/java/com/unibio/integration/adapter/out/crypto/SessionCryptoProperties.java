package com.unibio.integration.adapter.out.crypto;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

@Getter
@Setter
@ConfigurationProperties(prefix = "unibio.integration.session-crypto")
public class SessionCryptoProperties {

    private String key;
    private String keyRef = "local-dev-v1";
}

