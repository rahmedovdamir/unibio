package com.unibio.identity.adapter.out.persistence;

import com.unibio.identity.domain.model.User;

final class UserPersistenceMapper {

    private UserPersistenceMapper() {
    }

    static User toDomain(UserJpaEntity entity) {
        return new User(entity.getId(), entity.getStatus(), entity.getRoles(), entity.getCreatedAt());
    }

    static UserJpaEntity toEntity(User user) {
        UserJpaEntity entity = new UserJpaEntity();
        entity.setId(user.id());
        entity.setStatus(user.status());
        entity.setCreatedAt(user.createdAt());
        entity.setRoles(user.roles());
        return entity;
    }
}
