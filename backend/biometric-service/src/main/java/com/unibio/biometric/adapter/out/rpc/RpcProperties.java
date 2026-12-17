package com.unibio.biometric.adapter.out.rpc;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

@Getter
@Setter
@ConfigurationProperties(prefix = "biometric.rpc")
public class RpcProperties {
    private Endpoint identity;
    private Endpoint integration;
    private Endpoint engine;
    private String assertionKey;
    @Getter @Setter
    public static class Endpoint {
        private String host;
        private int port;
        private String audience;
        private String signingKey;
        private boolean mtlsRequired;
        private String ca;
        private String certificate;
        private String privateKey;
    }
}
