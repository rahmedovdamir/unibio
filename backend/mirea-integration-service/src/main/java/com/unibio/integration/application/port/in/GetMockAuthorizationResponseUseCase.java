package com.unibio.integration.application.port.in;

import com.unibio.integration.domain.model.UniversityAuthorizationResponse;

public interface GetMockAuthorizationResponseUseCase {

    UniversityAuthorizationResponse get(String requestId);
}
