package com.unibio.identity.application.exception;

public class ExternalAuthenticationException extends RuntimeException {

    public ExternalAuthenticationException() {
        super("External authentication was not verified", null, false, false);
    }
}
