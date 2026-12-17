package com.unibio.integration.application.service;

import com.unibio.integration.application.port.in.CredentialLoginUseCase;
import com.unibio.integration.application.port.out.CredentialLoginAttemptRepository;
import com.unibio.integration.application.port.out.MockBindingRepository;
import com.unibio.integration.domain.exception.UniversityIdentityException;
import com.unibio.integration.domain.model.CredentialLoginAttempt;
import com.unibio.integration.domain.model.IntegrationSource;
import com.unibio.integration.domain.model.UniversityProfile;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Locale;

@Service
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "unibio.integration.identity", name = "mode", havingValue = "mock", matchIfMissing = true)
public class MockCredentialLoginService implements CredentialLoginUseCase {
    private final CredentialLoginAttemptRepository attempts;
    private final MockLoginPolicy policy;
    private final Clock clock;
    private final MockBindingRepository bindings;

    @Override
    @Transactional(noRollbackFor = UniversityIdentityException.class)
    public LoginResult login(String reference, String binding, String login, String password) {
        validateReference(reference, binding);
        if (login == null || login.isBlank() || login.length() > 200
                || password == null || password.isBlank() || password.length() > 1024) {
            throw new UniversityIdentityException();
        }
        Instant now = Instant.now(clock);
        String accountHash = hash(login.strip().toLowerCase(Locale.ROOT));
        attempts.lockAccount(accountHash);
        if (attempts.countRecent(accountHash, now.minusSeconds(60)) >= 5) {
            throw new UniversityIdentityException();
        }
        boolean valid = "student".equals(login) && "mock-password".equals(password);
        Instant expires = now.plus(policy.attemptTtl());
        boolean authenticated = valid && !policy.mfaRequired();
        attempts.insert(new CredentialLoginAttempt(hash(reference), binding, accountHash, tupleHash(),
                now, expires, 0, !valid || authenticated));
        if (!valid) {
            throw new UniversityIdentityException();
        }
        if (!authenticated) return new LoginResult(Status.CHALLENGE_REQUIRED, expires, "", "", null, null, false);
        return authenticated(hash(reference), binding, expires, false);
    }

    @Override
    @Transactional(noRollbackFor = UniversityIdentityException.class)
    public LoginResult completeMfa(String reference, String binding, String code) {
        validateReference(reference, binding);
        CredentialLoginAttempt attempt = attempts.findForUpdate(hash(reference))
                .orElseThrow(UniversityIdentityException::new);
        if (attempt.consumed() || !tupleHash().equals(attempt.mockTupleHash()) || !Instant.now(clock).isBefore(attempt.expiresAt())
                || !MessageDigest.isEqual(binding.getBytes(StandardCharsets.UTF_8),
                        attempt.browserBindingHash().getBytes(StandardCharsets.UTF_8))) {
            throw new UniversityIdentityException();
        }
        boolean valid = "123456".equals(code);
        int failures = attempt.failures() + (valid ? 0 : 1);
        attempts.finish(attempt.referenceHash(), failures, valid || failures >= 5);
        if (!valid) {
            throw new UniversityIdentityException();
        }
        return authenticated(attempt.referenceHash(), binding, attempt.expiresAt(), true);
    }

    private LoginResult authenticated(String attempt, String binding, Instant expires, boolean mfa) {
        if ("urn:unibio:provider:pulse".equalsIgnoreCase(policy.issuer())) throw new UniversityIdentityException();
        var pending = bindings.stage(attempt, binding, policy.issuer(), policy.externalSubject(), expires);
        return new LoginResult(Status.AUTHENTICATED, expires, policy.issuer(), policy.externalSubject(),
                new UniversityProfile(policy.displayName(), IntegrationSource.MOCK), pending, mfa);
    }

    @Override
    @Transactional
    public Receipt bind(Bind command) {
        if (command.pendingReference() == null || command.userId() == null || command.generation() <= 0
                || !command.attemptHash().matches("[0-9a-f]{64}")
                || !command.browserBindingHash().matches("[0-9a-f]{64}")
                || !policy.issuer().equals(command.issuer()) || !policy.externalSubject().equals(command.subject())
                || "urn:unibio:provider:pulse".equalsIgnoreCase(command.issuer())) {
            throw new UniversityIdentityException();
        }
        return bindings.bind(command);
    }

    private void validateReference(String reference, String binding) {
        if (reference == null || !reference.matches("[A-Za-z0-9_-]{43}")
                || binding == null || !binding.matches("[0-9a-f]{64}")) {
            throw new UniversityIdentityException();
        }
    }

    private String tupleHash() {
        return hash("MOCK:" + policy.issuer().length() + ":" + policy.issuer() + policy.externalSubject());
    }

    private static String hash(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is required", exception);
        }
    }
}
