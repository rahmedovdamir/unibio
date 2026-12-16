package com.unibio.identity.adapter.out.crypto;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class OpaqueTokenTests {

    private final SecureOpaqueTokenGenerator generator = new SecureOpaqueTokenGenerator();
    private final Sha256TokenHashAdapter hashes = new Sha256TokenHashAdapter();

    @Test
    void generatesAtLeast256BitsAndStoresOnlyHash() {
        String first = generator.generate();
        String second = generator.generate();

        assertThat(first).hasSize(43).isNotEqualTo(second);
        assertThat(hashes.hash(first)).hasSize(64).isNotEqualTo(first);
        assertThat(hashes.hash(first)).isEqualTo(hashes.hash(first));
    }
}
