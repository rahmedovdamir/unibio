package com.unibio.biometric.application.port;

import com.unibio.biometric.domain.Actor;

public interface EnrollmentPhotoPort {
    Photo get(Actor actor);
    record Photo(byte[] image, String source) {
        @Override public String toString() { return "Photo[REDACTED]"; }
    }
}
