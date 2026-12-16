package com.unibio.identity.application.port.out;

import com.unibio.identity.domain.model.ExternalAccountLink;

import java.util.Optional;
import java.util.UUID;

public interface ExternalAccountLinkRepository {

    Optional<ExternalAccountLink> findByIssuerAndExternalSubject(String issuer, String externalSubject);

    Optional<ExternalAccountLink> findByUserId(UUID userId);

    ExternalAccountLink save(ExternalAccountLink link);
}
