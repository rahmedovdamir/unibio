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
import com.unibio.identity.application.exception.IntegrationUnavailableException;
import com.unibio.identity.application.port.out.LoginBindingRepository;
import com.unibio.identity.application.port.out.LoginBindingRepository.Pending;
import com.unibio.identity.application.port.out.UniversityIdentityPort.Bind;
import com.unibio.identity.application.port.out.UniversityIdentityPort.BindReceipt;
import com.unibio.identity.application.port.out.UniversityIdentityPort.CredentialResult;
import com.unibio.identity.application.port.out.UniversityIdentityPort.LoginStatus;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import com.unibio.identity.application.model.AuthenticatedUser;
import com.unibio.identity.application.port.out.LocalSessionRepository;
import com.unibio.identity.domain.model.LocalSession;
import com.unibio.identity.domain.model.IdentitySource;
import java.time.Instant;

import static com.unibio.identity.domain.exception.LoginAttemptValidationException.Reason.BROWSER_BINDING_MISMATCH;
import static com.unibio.identity.domain.exception.LoginAttemptValidationException.Reason.UNKNOWN_STATE;

@Service
@RequiredArgsConstructor
public class CredentialMireaLoginService implements CredentialMireaLoginUseCase {
    private static final String LOGIN_CONTEXT = "urn:unibio:credential-login";
    private final LocalSessionRepository localSessions;
    private final LoginAttemptRepository attempts;
    private final AccountConsentRepository consents;
    private final UniversityIdentityPort university;
    private final MireaLoginApplicationService sessions;
    private final OpaqueTokenGenerator tokens;
    private final TokenHashPort hashes;
    private final AccountConsentDocument document;
    private final LoginFlowPolicy policy;
    private final Clock clock;

    private final LoginBindingRepository bindings;
    private final TransactionTemplate transactions;

    @Override
    public LoginResponse login(String login, String password, boolean accepted, String version, String documentHash) {
        document.verify(accepted, version, documentHash);
        if (login == null || login.isBlank() || login.length() > 200
                || password == null || password.isBlank() || password.length() > 1024) {
            throw new IllegalArgumentException("Invalid credentials");
        }
        String reference = tokens.generate();
        String binding = tokens.generate();
        String browser = hashes.hash(binding);
        Instant start = clock.instant();
        CredentialResult result = university.login(reference, browser, login, password);
        if (terminal(result)) return stopped(result);
        Instant expires = earlier(start.plus(policy.attemptTtl()), result.expiresAt());
        String hash = hashes.hash(reference);
        LoginAttempt attempt = LoginAttempt.create(hash, browser, LOGIN_CONTEXT, expires);
        Pending pending = transactions.execute(tx -> {
            Instant now = clock.instant();
            if (!now.isBefore(expires)) throw new ExternalAuthenticationException();
            attempts.save(attempt);
            consents.record(hash, version, documentHash, now, now.plusSeconds(365L * 24 * 60 * 60));
            return stage(attempt, result, null);
        });
        return pending == null ? challenge(reference, binding, expires) : bind(pending);
    }

    @Override
    public LoginResponse completeMfa(String reference, String binding, String code) {
        validate(reference, binding);
        if (code == null || !code.matches("[0-9]{6}")) throw new IllegalArgumentException("Invalid MFA code");
        String hash = hashes.hash(reference);
        String browser = hashes.hash(binding);
        transactions.executeWithoutResult(tx -> requireChallenge(hash, browser));
        // Ни вызов MFA, ни bind не удерживают транзакцию Identity.
        CredentialResult result = university.completeMfa(reference, browser, code);
        Instant verifiedAt = result.verifiedMockMfa() || (result.identity() != null
                && result.identity().source() == IdentitySource.PULSE) ? clock.instant() : null;
        return switch (result.status()) {
            case FAILED, REQUIRED_ACTION -> {
                transactions.executeWithoutResult(tx -> attempts.save(
                        requireChallenge(hash, browser).consume(browser, LOGIN_CONTEXT, clock.instant())));
                yield stopped(result);
            }
            case CHALLENGE_REQUIRED -> {
                Instant expires = transactions.execute(tx -> {
                    var attempt = requireChallenge(hash, browser);
                    Instant deadline = earlier(attempt.expiresAt(), result.expiresAt());
                    if (!clock.instant().isBefore(deadline)) throw new ExternalAuthenticationException();
                    attempts.save(LoginAttempt.create(hash, browser, LOGIN_CONTEXT, deadline));
                    return deadline;
                });
                yield challenge(reference, binding, expires);
            }
            case AUTHENTICATED -> bind(transactions.execute(tx ->
                    stage(requireChallenge(hash, browser), result, verifiedAt)));
        };
    }

    private String stepUpBinding(AuthenticatedUser actor) {
        return hashes.hash("step-up:" + actor.session().tokenHash());
    }

    @Override
    public LoginResponse startStepUp(AuthenticatedUser actor, String login, String password) {
        if (login == null || login.isBlank() || login.length() > 200
                || password == null || password.isBlank() || password.length() > 1024) {
            throw new IllegalArgumentException("Invalid credentials");
        }
        String reference = tokens.generate();
        var result = university.login(reference, stepUpBinding(actor), login, password);
        if (result.status() != LoginStatus.CHALLENGE_REQUIRED) {
            return new LoginResponse("FAILED", null, null, null, null);
        }
        return challenge(reference, null, result.expiresAt());
    }

    @Override
    public LoginResponse verifyStepUp(AuthenticatedUser actor, String reference, String code) {
        String binding = stepUpBinding(actor);
        validate(reference, binding);
        if (code == null || !code.matches("[0-9]{6}")) throw new IllegalArgumentException("Invalid MFA code");
        var result = university.completeMfa(reference, binding, code);
        if (result.status() == LoginStatus.CHALLENGE_REQUIRED) return challenge(reference, null, result.expiresAt());
        var account = actor.externalAccount();
        var identity = result.identity();
        if (result.status() != LoginStatus.AUTHENTICATED || identity == null || identity.source() != IdentitySource.PULSE
                || !account.issuer().equals(identity.issuer()) || !account.externalSubject().equals(identity.externalSubject())) {
            return new LoginResponse("FAILED", null, null, null, null);
        }
        // После сетевого вызова повторно проверяем сеанс под блокировкой, не продлевая его.
        return transactions.execute(tx -> {
            var session = localSessions.findAllByUserIdForUpdate(actor.user().id()).stream()
                    .filter(item -> item.tokenHash().equals(actor.session().tokenHash()))
                    .findFirst().orElseThrow(ExternalAuthenticationException::new);
            Instant now = clock.instant();
            if (!session.isUsableAt(now) || !now.isBefore(result.expiresAt())) throw new ExternalAuthenticationException();
            localSessions.save(LocalSession.issue(session.tokenHash(), session.userId(), session.expiresAt(), now));
            return new LoginResponse("VERIFIED", null, null, null, session.expiresAt());
        });
    }

    @Override
    public LoginResponse resume(String reference, String binding) {
        validate(reference, binding);
        String hash = hashes.hash(reference);
        String browser = hashes.hash(binding);
        Pending pending = transactions.execute(tx -> {
            requireActive(hash, browser);
            var found = bindings.find(hash, browser).orElseThrow(ExternalAuthenticationException::new);
            if (!clock.instant().isBefore(found.bindUntil())) throw new ExternalAuthenticationException();
            bindings.claimResume(hash);
            return found;
        });
        return bind(pending);
    }

    private Pending stage(LoginAttempt attempt, CredentialResult result, Instant verifiedAt) {
        if (result.status() == LoginStatus.CHALLENGE_REQUIRED) return null;
        if (result.status() != LoginStatus.AUTHENTICATED || result.pendingReference() == null
                || result.identity() == null || result.profile() == null
                || (result.identity().source() != IdentitySource.PULSE && result.verifiedMockMfa() != (verifiedAt != null))) throw new ExternalAuthenticationException();
        Instant until = earlier(attempt.expiresAt(), result.expiresAt());
        var identity = result.identity();
        long generation = bindings.reserve(identity.issuer(), identity.externalSubject());
        var user = sessions.resolveAccount(identity, result.profile());
        if (!clock.instant().isBefore(until)) throw new ExternalAuthenticationException();
        var command = new Bind(result.pendingReference(), attempt.stateHash(), attempt.browserBindingHash(),
                identity.issuer(), identity.externalSubject(), user, generation);
        Pending pending = new Pending(command, until, verifiedAt);
        bindings.save(pending);
        return pending;
    }

    private LoginResponse bind(Pending pending) {
        Bind cmd = pending.command();
        BindReceipt receipt = bindOnceOrRetry(cmd);
        if (receipt == null || receipt.id() == null || !cmd.userId().equals(receipt.userId())
                || cmd.generation() != receipt.generation() || !cmd.pendingReference().equals(receipt.pendingReference())
                || receipt.expiresAt() == null) throw new ExternalAuthenticationException();
        return transactions.execute(tx -> {
            var attempt = requireActive(cmd.attemptHash(), cmd.bindingHash());
            var current = bindings.find(cmd.attemptHash(), cmd.bindingHash())
                    .filter(saved -> saved.command().equals(cmd)).orElseThrow(ExternalAuthenticationException::new);
            bindings.activate(cmd);
            consents.bind(cmd.attemptHash(), cmd.userId());
            var session = sessions.activateBound(cmd, current.mfaVerifiedAt(), receipt.expiresAt());
            bindings.finish(cmd, hashes.hash(session.sessionToken()), receipt.id());
            Instant now = clock.instant();
            if (!now.isBefore(current.bindUntil()) || !now.isBefore(session.expiresAt())) {
                throw new ExternalAuthenticationException();
            }
            attempts.save(attempt.consume(cmd.bindingHash(), LOGIN_CONTEXT, now));
            return new LoginResponse("AUTHENTICATED", null, null, session.sessionToken(), session.expiresAt());
        });
    }

    private BindReceipt bindOnceOrRetry(Bind cmd) {
        try {
            return university.bind(cmd);
        } catch (IntegrationUnavailableException lostResponse) {
            // Повторяется только идемпотентный bind с тем же поколением, не пароль/OTP.
            return university.bind(cmd);
        }
    }

    private LoginAttempt requireActive(String hash, String browser) {
        var attempt = attempts.findByStateHashForUpdate(hash)
                .orElseThrow(() -> new LoginAttemptValidationException(UNKNOWN_STATE));
        attempt.consume(browser, LOGIN_CONTEXT, clock.instant());
        return attempt;
    }

    private LoginAttempt requireChallenge(String hash, String browser) {
        var attempt = requireActive(hash, browser);
        if (bindings.find(hash, browser).isPresent()) throw new ExternalAuthenticationException();
        return attempt;
    }

    private static void validate(String reference, String binding) {
        if (reference == null || !reference.matches("[A-Za-z0-9_-]{43}")) {
            throw new LoginAttemptValidationException(UNKNOWN_STATE);
        }
        if (binding == null || binding.isBlank() || binding.length() > 128) {
            throw new LoginAttemptValidationException(BROWSER_BINDING_MISMATCH);
        }
    }

    private static Instant earlier(Instant first, Instant second) {
        if (second == null) throw new ExternalAuthenticationException();
        return first.isBefore(second) ? first : second;
    }

    private static boolean terminal(CredentialResult result) {
        return result.status() == LoginStatus.FAILED || result.status() == LoginStatus.REQUIRED_ACTION;
    }

    private static LoginResponse stopped(CredentialResult result) {
        return new LoginResponse(result.status().name(), null, null, null, null);
    }

    private static LoginResponse challenge(String reference, String binding, Instant expires) {
        return new LoginResponse("CHALLENGE_REQUIRED", reference, binding, null, expires);
    }
}
