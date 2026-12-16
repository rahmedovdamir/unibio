package com.unibio.identity.application.model;

import com.unibio.identity.domain.model.ExternalAccountLink;
import com.unibio.identity.domain.model.LocalSession;
import com.unibio.identity.domain.model.User;

import java.util.Objects;

public record AuthenticatedUser(User user, ExternalAccountLink externalAccount, LocalSession session) {

    public AuthenticatedUser {
        Objects.requireNonNull(user, "user must not be null");
        Objects.requireNonNull(externalAccount, "externalAccount must not be null");
        Objects.requireNonNull(session, "session must not be null");
        if (!user.id().equals(externalAccount.userId()) || !user.id().equals(session.userId())) {
            throw new IllegalArgumentException("Authenticated user binding mismatch");
        }
    }
}
