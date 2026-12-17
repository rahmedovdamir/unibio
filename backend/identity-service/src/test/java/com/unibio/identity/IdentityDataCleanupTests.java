package com.unibio.identity;

import com.unibio.identity.adapter.out.persistence.IdentityDataCleanup;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.sql.Timestamp;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class IdentityDataCleanupTests extends AbstractIdentityComponentTest {
    @Autowired IdentityDataCleanup cleanup;

    @Test void expiresCredentialsWithoutDroppingCurrentConsentEvidence() {
        var user = UUID.randomUUID();
        var current = now.get();
        var past = Timestamp.from(current.minusSeconds(30));
        var future = Timestamp.from(current.plusSeconds(86400));
        jdbcTemplate.update("INSERT INTO identity.users (id, status, created_at) VALUES (?, 'ACTIVE', ?)", user, past);
        for (String id : new String[]{"a".repeat(64), "b".repeat(64), "c".repeat(64)}) {
            jdbcTemplate.update("INSERT INTO identity.login_attempts (state_hash, browser_binding_hash, redirect_uri, expires_at) VALUES (?, ?, ?, ?)",
                    id, "1".repeat(64), "urn:mock", id.startsWith("c") ? future : past);
        }
        jdbcTemplate.update("""
                INSERT INTO identity.account_consents (attempt_hash, user_id, document_version, document_hash, purpose,
                accepted_at, expires_at, evidence_reference) VALUES (?, ?, 'mock', 'hash', 'account', ?, ?, 'receipt')
                """, "a".repeat(64), user, past, future);
        jdbcTemplate.update("""
                INSERT INTO identity.account_consents (attempt_hash, document_version, document_hash, purpose,
                accepted_at, expires_at, evidence_reference) VALUES (?, 'mock', 'hash', 'account', ?, ?, 'unbound')
                """, "b".repeat(64), past, future);
        jdbcTemplate.update("INSERT INTO identity.local_sessions (token_hash, user_id, expires_at) VALUES (?, ?, ?)",
                "d".repeat(64), user, past);

        cleanup.run(current);
        cleanup.run(current);
        assertThat(jdbcTemplate.queryForList("SELECT evidence_reference FROM identity.account_consents", String.class))
                .containsExactly("receipt");
        assertThat(jdbcTemplate.queryForObject("SELECT redirect_uri FROM identity.login_attempts WHERE state_hash = ?",
                String.class, "a".repeat(64))).isEqualTo("urn:unibio:retired-login");
        assertThat(jdbcTemplate.queryForList("SELECT state_hash FROM identity.login_attempts", String.class))
                .containsExactlyInAnyOrder("a".repeat(64), "c".repeat(64));
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM identity.local_sessions", Integer.class)).isZero();
    }
}
