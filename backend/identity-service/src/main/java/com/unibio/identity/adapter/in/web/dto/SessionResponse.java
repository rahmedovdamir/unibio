package com.unibio.identity.adapter.in.web.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.unibio.identity.application.model.AuthenticatedUser;
import com.unibio.identity.domain.model.IdentitySource;
import com.unibio.identity.domain.model.Role;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record SessionResponse(
        boolean authenticated,
        UUID userId,
        Set<Role> roles,
        Instant expiresAt,
        IdentitySource source) {

    public static SessionResponse anonymous() {
        return new SessionResponse(false, null, null, null, null);
    }

    public static SessionResponse authenticated(AuthenticatedUser currentUser) {
        return new SessionResponse(
                true,
                currentUser.user().id(),
                currentUser.user().roles(),
                currentUser.session().expiresAt(),
                currentUser.externalAccount().source());
    }
}
