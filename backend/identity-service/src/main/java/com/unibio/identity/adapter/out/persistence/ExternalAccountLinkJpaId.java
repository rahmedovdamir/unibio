package com.unibio.identity.adapter.out.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import lombok.AllArgsConstructor;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.io.Serializable;

@Getter
@Setter
@Embeddable
@NoArgsConstructor
@AllArgsConstructor
@EqualsAndHashCode
class ExternalAccountLinkJpaId implements Serializable {

    @Column(nullable = false, length = 200)
    private String issuer;

    @Column(name = "external_subject", nullable = false, length = 512)
    private String externalSubject;
}
