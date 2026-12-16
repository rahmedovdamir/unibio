package com.unibio.integration.application.port.in;

import com.unibio.integration.domain.model.UniversityLoginStart;

public interface StartUniversityLoginUseCase {

    UniversityLoginStart start(StartUniversityLoginCommand command);
}
