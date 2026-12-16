package com.unibio.integration.application.port.in;

public record GetUniversityProfileQuery(
        String profileReference,
        String issuer,
        String externalSubject) {

    public GetUniversityProfileQuery {
        if (profileReference == null || profileReference.isBlank()
                || issuer == null || issuer.isBlank()
                || externalSubject == null || externalSubject.isBlank()) {
            throw new IllegalArgumentException("Verified profile binding must not be blank");
        }
    }
}
