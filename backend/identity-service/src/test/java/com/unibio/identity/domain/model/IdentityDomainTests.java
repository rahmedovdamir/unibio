package com.unibio.identity.domain.model;

import com.unibio.identity.domain.exception.LoginAttemptValidationException;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class IdentityDomainTests {

    private static final Instant NOW = Instant.parse("2026-12-16T08:00:00Z");
    private static final String HASH_A = "a".repeat(64);
    private static final String HASH_B = "b".repeat(64);

    @Test
    void newUserIsActiveStudentWithoutAdministrativeRoles() {
        User user = User.newStudent(UUID.randomUUID(), NOW);

        assertThat(user.status()).isEqualTo(UserStatus.ACTIVE);
        assertThat(user.roles()).containsExactly(Role.STUDENT);
        assertThat(user.roles()).doesNotContain(Role.ADMIN, Role.SUPPORT, Role.SECURITY_AUDITOR);
    }

    @Test
    void userRolesAreImmutable() {
        User user = new User(UUID.randomUUID(), UserStatus.ACTIVE, Set.of(Role.STUDENT), NOW);

        assertThatThrownBy(() -> user.roles().add(Role.ADMIN))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void sessionExpiresAndCanBeRevokedIdempotently() {
        LocalSession session = LocalSession.issue(HASH_A, UUID.randomUUID(), NOW.plusSeconds(60));

        assertThat(session.isUsableAt(NOW)).isTrue();
        assertThat(session.isUsableAt(NOW.plusSeconds(60))).isFalse();
        LocalSession revoked = session.revoke(NOW.plusSeconds(10));
        assertThat(revoked.isUsableAt(NOW.plusSeconds(10))).isFalse();
        assertThat(revoked.revoke(NOW.plusSeconds(20))).isEqualTo(revoked);
    }

    @Test
    void loginAttemptIsBoundToBrowserAndSingleUse() {
        LoginAttempt attempt = LoginAttempt.create(HASH_A, HASH_B, "https://identity/callback", NOW.plusSeconds(60));

        LoginAttempt consumed = attempt.consume(HASH_B, "https://identity/callback", NOW);

        assertThat(consumed.consumedAt()).isEqualTo(NOW);
        assertThatThrownBy(() -> consumed.consume(HASH_B, "https://identity/callback", NOW))
                .isInstanceOfSatisfying(LoginAttemptValidationException.class, exception ->
                        assertThat(exception.reason()).isEqualTo(
                                LoginAttemptValidationException.Reason.REPLAYED_STATE));
    }

    @Test
    void loginAttemptRejectsExpiryAndAnotherBrowser() {
        LoginAttempt attempt = LoginAttempt.create(HASH_A, HASH_B, "https://identity/callback", NOW.plusSeconds(60));

        assertThatThrownBy(() -> attempt.consume(HASH_A, "https://identity/callback", NOW))
                .isInstanceOfSatisfying(LoginAttemptValidationException.class, exception ->
                        assertThat(exception.reason()).isEqualTo(
                                LoginAttemptValidationException.Reason.BROWSER_BINDING_MISMATCH));
        assertThatThrownBy(() -> attempt.consume(HASH_B, "https://identity/callback", NOW.plusSeconds(60)))
                .isInstanceOfSatisfying(LoginAttemptValidationException.class, exception ->
                        assertThat(exception.reason()).isEqualTo(
                                LoginAttemptValidationException.Reason.EXPIRED_STATE));
    }
}
