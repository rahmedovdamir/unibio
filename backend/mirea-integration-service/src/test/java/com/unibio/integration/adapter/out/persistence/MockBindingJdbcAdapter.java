package com.unibio.integration.adapter.out.persistence;

import com.unibio.integration.application.port.in.CredentialLoginUseCase.Bind;
import com.unibio.integration.application.port.in.CredentialLoginUseCase.Receipt;
import com.unibio.integration.application.port.out.MockBindingRepository;
import com.unibio.integration.application.port.out.SessionCipher;
import com.unibio.integration.domain.exception.UniversityIdentityException;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
public class MockBindingJdbcAdapter implements MockBindingRepository {
    private final JdbcTemplate db;
    private final SessionCipher cipher;
    private final Clock clock;

    @Override
    public UUID stage(String attemptHash, String binding, String issuer, String subject, Instant deadline) {
        UUID reference = UUID.randomUUID();
        Instant until = deadline.truncatedTo(ChronoUnit.SECONDS);
        byte[] ciphertext = cipher.encrypt(reference, context(attemptHash, binding, issuer, subject, until));
        db.update("""
                INSERT INTO mock_login_bindings (reference_hash, attempt_hash, encrypted_context, key_ref, bind_until)
                VALUES (?, ?, ?, ?, ?)
                """, hash(reference.toString()), attemptHash, ciphertext, cipher.keyRef(), Timestamp.from(until));
        return reference;
    }

    @Override
    public Receipt bind(Bind cmd) {
        String referenceHash = hash(cmd.pendingReference().toString());
        var row = db.query("""
                SELECT * FROM mock_login_bindings WHERE reference_hash = ? AND attempt_hash = ? FOR UPDATE
                """, (rs, n) -> new Pending(rs.getTimestamp("bind_until").toInstant(),
                rs.getBytes("encrypted_context"), rs.getString("key_ref"), rs.getObject("user_id", UUID.class),
                rs.getLong("generation"), rs.getObject("receipt_id", UUID.class), rs.getTimestamp("session_expires_at")),
                referenceHash, cmd.attemptHash()).stream().findFirst().orElseThrow(UniversityIdentityException::new);
        if (!clock.instant().isBefore(row.until()) || !cipher.keyRef().equals(row.key())
                || !context(cmd.attemptHash(), cmd.browserBindingHash(), cmd.issuer(), cmd.subject(), row.until())
                        .equals(cipher.decrypt(cmd.pendingReference(), row.ciphertext()))) {
            throw new UniversityIdentityException();
        }
        String tuple = tupleHash(cmd.issuer(), cmd.subject());
        if (row.receipt() == null) {
            db.update("""
                    INSERT INTO mock_binding_owners (tuple_hash, user_id, last_generation)
                    VALUES (?, ?, 0) ON CONFLICT DO NOTHING
                    """, tuple, cmd.userId());
        }
        long latest = db.query("""
                SELECT last_generation FROM mock_binding_owners WHERE tuple_hash = ? AND user_id = ? FOR UPDATE
                """, (rs, n) -> rs.getLong(1), tuple, cmd.userId()).stream()
                .findFirst().orElseThrow(UniversityIdentityException::new);
        Instant now = clock.instant();
        if (!now.isBefore(row.until())) throw new UniversityIdentityException();
        if (row.receipt() != null) {
            if (!cmd.userId().equals(row.userId()) || cmd.generation() != row.generation()
                    || latest != row.generation() || !now.isBefore(row.expiry().toInstant())) {
                throw new UniversityIdentityException();
            }
            return new Receipt(row.receipt(), cmd.userId(), latest, cmd.pendingReference(), row.expiry().toInstant());
        }
        if (latest >= cmd.generation()) throw new UniversityIdentityException();
        db.update("UPDATE mock_binding_owners SET last_generation = ? WHERE tuple_hash = ?", cmd.generation(), tuple);
        UUID id = UUID.randomUUID();
        Instant expires = now.plus(8, ChronoUnit.HOURS).truncatedTo(ChronoUnit.SECONDS);
        db.update("""
                UPDATE mock_login_bindings SET user_id = ?, generation = ?, receipt_id = ?, session_expires_at = ?
                WHERE reference_hash = ?
                """, cmd.userId(), cmd.generation(), id, Timestamp.from(expires), referenceHash);
        return new Receipt(id, cmd.userId(), cmd.generation(), cmd.pendingReference(), expires);
    }

    @Override
    public boolean hasCurrentBinding(UUID userId, String issuer, String subject) {
        return Boolean.TRUE.equals(db.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM mock_binding_owners o
                  JOIN mock_login_bindings b ON b.user_id = o.user_id AND b.generation = o.last_generation
                  WHERE o.tuple_hash = ? AND o.user_id = ? AND b.receipt_id IS NOT NULL
                    AND b.session_expires_at > ?)
                """, Boolean.class, tupleHash(issuer, subject), userId, Timestamp.from(clock.instant())));
    }

    private static String tupleHash(String issuer, String subject) {
        // Длина issuer разделяет части ключа даже при двоеточиях в issuer или subject.
        return hash("MOCK:" + issuer.length() + ":" + issuer + subject);
    }

    private static Map<String, String> context(String attempt, String binding, String issuer,
                                               String subject, Instant deadline) {
        return Map.of("source", "MOCK", "attempt", attempt, "browser", binding,
                "issuer", issuer, "subject", subject, "deadline", deadline.toString());
    }

    private static String hash(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable");
        }
    }

    private record Pending(Instant until, byte[] ciphertext, String key, UUID userId, long generation,
                           UUID receipt, Timestamp expiry) {}
}
