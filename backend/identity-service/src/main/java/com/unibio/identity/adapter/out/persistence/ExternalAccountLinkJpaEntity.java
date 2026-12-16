package com.unibio.identity.adapter.out.persistence;

import com.unibio.identity.domain.model.IdentitySource;
import jakarta.persistence.Column;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

@Entity
@Getter
@Setter
@NoArgsConstructor
@Table(name = "external_account_links", schema = "identity")
class ExternalAccountLinkJpaEntity {

    @EmbeddedId
    private ExternalAccountLinkJpaId id;

    @Column(name = "user_id", nullable = false)
    private UUID userId;

    @Column(name = "linked_at", nullable = false)
    private Instant linkedAt;

    @Column(name = "display_name", nullable = false, length = 200)
    private String displayName;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private IdentitySource source;
}
