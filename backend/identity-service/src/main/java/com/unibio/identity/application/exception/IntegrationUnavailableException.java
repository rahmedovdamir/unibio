package com.unibio.identity.application.exception;

public class IntegrationUnavailableException extends RuntimeException {

    public IntegrationUnavailableException() {
        super("University integration is unavailable", null, false, false);
    }
}
