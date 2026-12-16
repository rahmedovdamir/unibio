package com.unibio.integration.application.port.out;

import com.unibio.integration.application.port.in.CompleteUniversityLoginCommand;
import com.unibio.integration.application.port.in.GetUniversityProfileQuery;
import com.unibio.integration.application.port.in.StartUniversityLoginCommand;
import com.unibio.integration.domain.model.UniversityAuthorizationResponse;
import com.unibio.integration.domain.model.UniversityLoginStart;
import com.unibio.integration.domain.model.UniversityProfile;
import com.unibio.integration.domain.model.VerifiedUniversityIdentity;

public interface UniversityIdentityPort {

    UniversityLoginStart start(StartUniversityLoginCommand command);

    UniversityAuthorizationResponse authorizationResponse(String requestId);

    VerifiedUniversityIdentity complete(CompleteUniversityLoginCommand command);

    UniversityProfile getProfile(GetUniversityProfileQuery query);
}
