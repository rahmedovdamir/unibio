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
        Instant now = Instant.now(clock);
        if (verified.source() != profile.source()) {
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
            if (!user.isActive()) {
                throw new ExternalAuthenticationException();
            }
            accountLink = accountLink.updateVerifiedProfile(profile.displayName(), verified.source());
        }
        accountLinks.save(accountLink);

        sessions.findAllByUserIdForUpdate(user.id()).stream()
                .map(session -> session.revoke(now))
                .forEach(sessions::save);
        String sessionToken = tokenGenerator.generate();
        Instant sessionExpiresAt = now.plus(sessionPolicy.tokenTtl());
        sessions.save(LocalSession.issue(tokenHashes.hash(sessionToken), user.id(), sessionExpiresAt));
        return new MireaLoginCompletion(sessionToken, sessionExpiresAt, user.id());
    }

    private static Instant earlier(Instant first, Instant second) {
        if (second == null) {
            throw new ExternalAuthenticationException();
        }
        return first.isBefore(second) ? first : second;
    }
}
