package com.unibio.identity.adapter.out.persistence;

import com.unibio.identity.domain.model.ExternalAccountLink;

final class ExternalAccountLinkPersistenceMapper {

    private ExternalAccountLinkPersistenceMapper() {
    }

    static ExternalAccountLink toDomain(ExternalAccountLinkJpaEntity entity) {
        return new ExternalAccountLink(
                entity.getId().getIssuer(),
                entity.getId().getExternalSubject(),
                entity.getUserId(),
                entity.getLinkedAt(),
                entity.getDisplayName(),
                entity.getSource());
    }

    static ExternalAccountLinkJpaEntity toEntity(ExternalAccountLink link) {
        ExternalAccountLinkJpaEntity entity = new ExternalAccountLinkJpaEntity();
        entity.setId(new ExternalAccountLinkJpaId(link.issuer(), link.externalSubject()));
        entity.setUserId(link.userId());
        entity.setLinkedAt(link.linkedAt());
        entity.setDisplayName(link.displayName());
        entity.setSource(link.source());
        return entity;
    }
}
