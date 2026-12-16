package com.unibio.identity.application.port.out;

public interface TokenHashPort {

    String hash(String token);
}
