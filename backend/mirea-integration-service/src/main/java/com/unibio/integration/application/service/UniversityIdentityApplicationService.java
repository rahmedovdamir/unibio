package com.unibio.integration.application.service;

import com.unibio.integration.application.port.in.CompleteUniversityLoginCommand;
import com.unibio.integration.application.port.in.CompleteUniversityLoginUseCase;
import com.unibio.integration.application.port.in.GetMockAuthorizationResponseUseCase;
import com.unibio.integration.application.port.in.GetUniversityProfileQuery;
import com.unibio.integration.application.port.in.GetUniversityProfileUseCase;
import com.unibio.integration.application.port.in.StartUniversityLoginCommand;
import com.unibio.integration.application.port.in.StartUniversityLoginUseCase;
import com.unibio.integration.application.port.out.UniversityIdentityPort;
import com.unibio.integration.domain.model.UniversityAuthorizationResponse;
import com.unibio.integration.domain.model.UniversityLoginStart;
import com.unibio.integration.domain.model.UniversityProfile;
import com.unibio.integration.domain.model.VerifiedUniversityIdentity;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "unibio.integration", name = "mode", havingValue = "mock", matchIfMissing = true)
public class UniversityIdentityApplicationService implements StartUniversityLoginUseCase,
        CompleteUniversityLoginUseCase, GetUniversityProfileUseCase, GetMockAuthorizationResponseUseCase {

    private final UniversityIdentityPort universityIdentity;

    @Override
    public UniversityLoginStart start(StartUniversityLoginCommand command) {
        return universityIdentity.start(command);
    }

    @Override
    public UniversityAuthorizationResponse get(String requestId) {
        return universityIdentity.authorizationResponse(requestId);
    }

    @Override
    public VerifiedUniversityIdentity complete(CompleteUniversityLoginCommand command) {
        return universityIdentity.complete(command);
    }

    @Override
    public UniversityProfile get(GetUniversityProfileQuery query) {
        return universityIdentity.getProfile(query);
    }
}
