package com.unibio.identity.domain.model;

import java.time.Instant;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

public record User(UUID id, UserStatus status, Set<Role> roles, Instant createdAt) {

    public User {
        Objects.requireNonNull(id, "id must not be null");
        Objects.requireNonNull(status, "status must not be null");
        Objects.requireNonNull(createdAt, "createdAt must not be null");
        if (roles == null || roles.isEmpty()) {
            throw new IllegalArgumentException("User must have at least one role");
        }
        roles = Set.copyOf(roles);
    }

    public static User newStudent(UUID id, Instant createdAt) {
        return new User(id, UserStatus.ACTIVE, Set.of(Role.STUDENT), createdAt);
    }

    public boolean isActive() {
        return status == UserStatus.ACTIVE;
    }
}
