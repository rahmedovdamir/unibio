package com.unibio.integration.application.port.in;

import com.unibio.integration.domain.model.UniversityProfile;

public interface GetUniversityProfileUseCase {

    UniversityProfile get(GetUniversityProfileQuery query);
}
