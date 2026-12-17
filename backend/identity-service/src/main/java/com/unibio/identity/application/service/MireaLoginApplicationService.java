package com.unibio.identity.application.service;

import com.unibio.identity.application.exception.ExternalAuthenticationException;
import com.unibio.identity.application.model.VerifiedIdentity;
import com.unibio.identity.application.model.VerifiedProfile;
import com.unibio.identity.application.port.in.CompleteMireaLoginUseCase;
import com.unibio.identity.application.port.in.StartMireaLoginUseCase;
import com.unibio.identity.application.port.out.ExternalAccountLinkRepository;
import com.unibio.identity.application.port.out.LocalSessionRepository;
import com.unibio.identity.application.port.out.LoginAttemptRepository;
import com.unibio.identity.application.port.out.OpaqueTokenGenerator;
import com.unibio.identity.application.port.out.TokenHashPort;
import com.unibio.identity.application.port.out.UniversityIdentityPort;
import com.unibio.identity.application.port.out.UserRepository;
import com.unibio.identity.domain.exception.LoginAttemptValidationException;
import com.unibio.identity.domain.model.ExternalAccountLink;
import com.unibio.identity.domain.model.LocalSession;
import com.unibio.identity.domain.model.IdentitySource;
import com.unibio.identity.application.port.out.UniversityIdentityPort.Bind;
import com.unibio.identity.domain.model.LoginAttempt;
import com.unibio.identity.domain.model.User;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

import static com.unibio.identity.domain.exception.LoginAttemptValidationException.Reason.BROWSER_BINDING_MISMATCH;
import static com.unibio.identity.domain.exception.LoginAttemptValidationException.Reason.UNKNOWN_STATE;

@Service
@RequiredArgsConstructor
public class MireaLoginApplicationService implements StartMireaLoginUseCase, CompleteMireaLoginUseCase {

    private final LoginAttemptRepository loginAttempts;
    private final UserRepository users;
    private final ExternalAccountLinkRepository accountLinks;
    private final LocalSessionRepository sessions;
    private final UniversityIdentityPort universityIdentity;
    private final OpaqueTokenGenerator tokenGenerator;
    private final TokenHashPort tokenHashes;
    private final Clock clock;
    private final LoginFlowPolicy loginPolicy;
    private final SessionPolicy sessionPolicy;

    @Override
    @Transactional
    public MireaLoginStart start() {
        Instant now = Instant.now(clock);
        String state = tokenGenerator.generate();
        String browserBinding = tokenGenerator.generate();
        UniversityIdentityPort.ExternalLoginStart externalStart = universityIdentity.start(
                new UniversityIdentityPort.StartExternalLoginCommand(state, loginPolicy.redirectUri()));
        Instant expiresAt = earlier(now.plus(loginPolicy.attemptTtl()), externalStart.expiresAt());
        loginAttempts.save(LoginAttempt.create(
                tokenHashes.hash(state),
                tokenHashes.hash(browserBinding),
                loginPolicy.redirectUri().toString(),
                expiresAt));
        return new MireaLoginStart(
                browserBinding,
                loginPolicy.verifyAuthorizationUrl(externalStart.authorizationUrl()),
                expiresAt);
    }

    @Override
    @Transactional
    public MireaLoginCompletion complete(CompleteMireaLoginCommand command) {
        if (command.state() == null || command.state().isBlank()) {
            throw new LoginAttemptValidationException(UNKNOWN_STATE);
        }
        if (command.browserBinding() == null || command.browserBinding().isBlank()) {
            throw new LoginAttemptValidationException(BROWSER_BINDING_MISMATCH);
        }
        if (command.authorizationCode() == null || command.authorizationCode().isBlank()) {
            throw new ExternalAuthenticationException();
        }

        Instant now = Instant.now(clock);
        LoginAttempt attempt = loginAttempts.findByStateHashForUpdate(tokenHashes.hash(command.state()))
                .orElseThrow(() -> new LoginAttemptValidationException(UNKNOWN_STATE));
        loginAttempts.save(attempt.consume(
                tokenHashes.hash(command.browserBinding()),
                loginPolicy.redirectUri().toString(),
                now));

        VerifiedIdentity verified = universityIdentity.complete(
                new UniversityIdentityPort.CompleteExternalLoginCommand(
                        command.authorizationCode(), command.state(), loginPolicy.redirectUri()));
        VerifiedProfile profile = universityIdentity.getProfile(
                new UniversityIdentityPort.GetExternalProfileQuery(
                        verified.profileReference(), verified.issuer(), verified.externalSubject()));
        return establish(verified, profile);
    }

    @Transactional
    public MireaLoginCompletion establish(VerifiedIdentity verified, VerifiedProfile profile) {
        return establish(verified, profile, null);
    }

    @Transactional
    public MireaLoginCompletion establish(VerifiedIdentity verified, VerifiedProfile profile, Instant mfaVerifiedAt) {
        return rotate(resolveAccount(verified, profile), mfaVerifiedAt, Instant.MAX);
    }

    UUID resolveAccount(VerifiedIdentity verified, VerifiedProfile profile) {
        Instant now = Instant.now(clock);
        if (verified.source() != profile.source()
                || !verified.issuer().equals(verified.issuer().strip())
                || (verified.source() == IdentitySource.PULSE) != "urn:unibio:provider:pulse".equals(verified.issuer())) {
            throw new ExternalAuthenticationException();
        }
        ExternalAccountLink accountLink = accountLinks
                .findByIssuerAndExternalSubject(verified.issuer(), verified.externalSubject())
                .orElse(null);
        User user;
        if (accountLink == null) {
            user = users.save(User.newStudent(UUID.randomUUID(), now));
            accountLink = ExternalAccountLink.create(
                    verified.issuer(),
                    verified.externalSubject(),
                    user.id(),
                    now,
                    profile.displayName(),
                    verified.source());
        } else {
            user = users.findById(accountLink.userId()).orElseThrow(ExternalAuthenticationException::new);
            if (!user.isActive() || accountLink.source() != verified.source()) {
                throw new ExternalAuthenticationException();
            }
            accountLink = accountLink.updateVerifiedProfile(profile.displayName(), verified.source());
        }
        accountLinks.save(accountLink);
        return user.id();
    }

    MireaLoginCompletion activateBound(Bind command, Instant mfaVerifiedAt, Instant boundUntil) {
        accountLinks.findByIssuerAndExternalSubject(command.issuer(), command.subject())
                .filter(link -> link.source() == ("urn:unibio:provider:pulse".equals(command.issuer()) ? IdentitySource.PULSE : IdentitySource.MOCK)
                        && link.userId().equals(command.userId()))
                .orElseThrow(ExternalAuthenticationException::new);
        users.findById(command.userId()).filter(User::isActive).orElseThrow(ExternalAuthenticationException::new);
        return rotate(command.userId(), mfaVerifiedAt, boundUntil);
    }

    private MireaLoginCompletion rotate(UUID userId, Instant mfaVerifiedAt, Instant boundUntil) {
        var previous = sessions.findAllByUserIdForUpdate(userId);
        Instant now = clock.instant();
        if (!now.isBefore(boundUntil)) throw new ExternalAuthenticationException();
        previous.stream()
                .map(session -> session.revoke(now))
                .forEach(sessions::save);
        String sessionToken = tokenGenerator.generate();
        Instant sessionExpiresAt = earlier(now.plus(sessionPolicy.tokenTtl()), boundUntil);
        sessions.save(LocalSession.issue(tokenHashes.hash(sessionToken), userId, sessionExpiresAt, mfaVerifiedAt));
        return new MireaLoginCompletion(sessionToken, sessionExpiresAt, userId);
    }

    private static Instant earlier(Instant first, Instant second) {
        if (second == null) {
            throw new ExternalAuthenticationException();
        }
        return first.isBefore(second) ? first : second;
    }
}
