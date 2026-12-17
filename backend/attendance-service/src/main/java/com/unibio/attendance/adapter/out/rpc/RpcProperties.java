package com.unibio.attendance.adapter.out.rpc;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

@Getter
@Setter
@ConfigurationProperties(prefix = "attendance.rpc")
public class RpcProperties {
    private Endpoint identity;
    private Endpoint integration;
    private Endpoint biometric;
    private String assertionKey;
    @Getter @Setter
    public static class Endpoint {
        private String host;
        private int port;
        private String audience;
        private String signingKey;
        private boolean mtlsRequired;
        private String ca = "";
        private String certificate = "";
        private String privateKey = "";
    }
}
