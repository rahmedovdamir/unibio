package com.unibio.integration.domain.exception;

public class UniversityIdentityException extends RuntimeException {

    public UniversityIdentityException() {
        super("University authorization response is invalid", null, false, false);
    }
}
