package com.unibio.identity.adapter.in.web.dto;

import com.unibio.identity.application.model.AuthenticatedUser;
import com.unibio.identity.domain.model.IdentitySource;
import com.unibio.identity.domain.model.Role;
import com.unibio.identity.domain.model.UserStatus;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;

public record MeResponse(
        UUID userId,
        UserStatus status,
        Set<Role> roles,
        Instant createdAt,
        String issuer,
        String displayName,
        String photoUrl,
        IdentitySource source) {

    public static MeResponse from(AuthenticatedUser currentUser) {
        return new MeResponse(
                currentUser.user().id(),
                currentUser.user().status(),
                currentUser.user().roles(),
                currentUser.user().createdAt(),
                currentUser.externalAccount().issuer(),
                currentUser.externalAccount().displayName(),
                currentUser.externalAccount().source() == IdentitySource.PULSE ? "/api/v1/biometrics/me/photo" : null,
                currentUser.externalAccount().source());
    }
}
