package com.unibio.identity.application.service;

import com.unibio.identity.application.exception.ExternalAuthenticationException;
import com.unibio.identity.application.port.in.CredentialMireaLoginUseCase;
import com.unibio.identity.application.port.out.AccountConsentRepository;
import com.unibio.identity.application.port.out.LoginAttemptRepository;
import com.unibio.identity.application.port.out.OpaqueTokenGenerator;
import com.unibio.identity.application.port.out.TokenHashPort;
import com.unibio.identity.application.port.out.UniversityIdentityPort;
import com.unibio.identity.domain.exception.LoginAttemptValidationException;
import com.unibio.identity.domain.model.LoginAttempt;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;

import static com.unibio.identity.domain.exception.LoginAttemptValidationException.Reason.BROWSER_BINDING_MISMATCH;
import static com.unibio.identity.domain.exception.LoginAttemptValidationException.Reason.UNKNOWN_STATE;

@Service
@RequiredArgsConstructor
public class CredentialMireaLoginService implements CredentialMireaLoginUseCase {
    private static final String LOGIN_CONTEXT = "urn:unibio:credential-login";
    private final LoginAttemptRepository attempts;
    private final AccountConsentRepository consents;
    private final UniversityIdentityPort university;
    private final MireaLoginApplicationService sessions;
    private final OpaqueTokenGenerator tokens;
    private final TokenHashPort hashes;
    private final AccountConsentDocument document;
    private final LoginFlowPolicy policy;
    private final Clock clock;

    @Override
    @Transactional
    public LoginResponse login(String login, String password, boolean accepted, String version, String documentHash) {
        document.verify(accepted, version, documentHash);
        if (login == null || login.isBlank() || login.length() > 200
                || password == null || password.isBlank() || password.length() > 1024) {
            throw new IllegalArgumentException("Invalid credentials");
        }
        String reference = tokens.generate();
        String binding = tokens.generate();
        Instant startedAt = Instant.now(clock);
        var result = university.login(reference, hashes.hash(binding), login, password);
        Instant now = Instant.now(clock);
        Instant expires = result.expiresAt().isBefore(startedAt.plus(policy.attemptTtl()))
                ? result.expiresAt() : startedAt.plus(policy.attemptTtl());
        if (!now.isBefore(expires)) {
            throw new ExternalAuthenticationException();
        }
        String attemptHash = hashes.hash(reference);
        LoginAttempt attempt = LoginAttempt.create(attemptHash, hashes.hash(binding), LOGIN_CONTEXT, expires);
        attempts.save(attempt);
        consents.record(attemptHash, version, documentHash, now, now.plusSeconds(365L * 24 * 60 * 60));
        if (result.authenticated()) {
            attempts.save(attempt.consume(hashes.hash(binding), LOGIN_CONTEXT, now));
            return authenticated(attemptHash, result);
        }
        return new LoginResponse("CHALLENGE_REQUIRED", reference, binding, null, expires);
    }

    @Override
    @Transactional
    public LoginResponse completeMfa(String reference, String binding, String code) {
        if (reference == null || !reference.matches("[A-Za-z0-9_-]{43}")) {
            throw new LoginAttemptValidationException(UNKNOWN_STATE);
        }
        if (binding == null || binding.isBlank()) {
            throw new LoginAttemptValidationException(BROWSER_BINDING_MISMATCH);
        }
        if (code == null || !code.matches("[0-9]{6}")) {
            throw new IllegalArgumentException("Invalid MFA code");
        }
        String hash = hashes.hash(reference);
        LoginAttempt attempt = attempts.findByStateHashForUpdate(hash)
                .orElseThrow(() -> new LoginAttemptValidationException(UNKNOWN_STATE));
        attempt.consume(hashes.hash(binding), LOGIN_CONTEXT, Instant.now(clock));
        var result = university.completeMfa(reference, hashes.hash(binding), code);
        if (!result.authenticated() || !Instant.now(clock).isBefore(result.expiresAt())) {
            throw new ExternalAuthenticationException();
        }
        attempts.save(attempt.consume(hashes.hash(binding), LOGIN_CONTEXT, Instant.now(clock)));
        return authenticated(hash, result);
    }

    private LoginResponse authenticated(String hash, UniversityIdentityPort.CredentialResult result) {
        var session = sessions.establish(result.identity(), result.profile());
        consents.bind(hash, session.userId());
        return new LoginResponse("AUTHENTICATED", null, null, session.sessionToken(), session.expiresAt());
    }
}
