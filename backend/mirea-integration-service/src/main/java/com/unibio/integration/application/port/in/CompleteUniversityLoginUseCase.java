package com.unibio.integration.application.port.in;

import com.unibio.integration.domain.model.VerifiedUniversityIdentity;

public interface CompleteUniversityLoginUseCase {

    VerifiedUniversityIdentity complete(CompleteUniversityLoginCommand command);
}
