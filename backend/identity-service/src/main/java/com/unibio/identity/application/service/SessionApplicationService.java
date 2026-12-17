package com.unibio.identity.application.service;

import com.unibio.identity.application.model.AuthenticatedUser;
import com.unibio.identity.application.port.in.LogoutUseCase;
import com.unibio.identity.application.port.in.ResolveSessionUseCase;
import com.unibio.identity.application.port.out.ExternalAccountLinkRepository;
import com.unibio.identity.application.port.out.LocalSessionRepository;
import com.unibio.identity.application.port.out.LoginBindingRepository;
import com.unibio.identity.application.port.out.TokenHashPort;
import com.unibio.identity.application.port.out.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;

@Service
@RequiredArgsConstructor
public class SessionApplicationService implements ResolveSessionUseCase, LogoutUseCase {
    @org.springframework.beans.factory.annotation.Value("${unibio.integration.client.auth-mode:pulse}")
    private String mode = "pulse";

    private static final int MAX_TOKEN_LENGTH = 128;

    private final LocalSessionRepository sessions;
    private final UserRepository users;
    private final ExternalAccountLinkRepository accountLinks;
    private final TokenHashPort tokenHashes;
    private final Clock clock;
    private final LoginBindingRepository bindings;

    @Override
    @Transactional(readOnly = true)
    public Optional<AuthenticatedUser> resolve(String sessionToken) {
        if (!isTokenShapeValid(sessionToken)) {
            return Optional.empty();
        }
        return resolveHash(tokenHashes.hash(sessionToken));
    }

    @Override
    @Transactional(readOnly = true)
    public boolean permitsDispatch(java.util.UUID subjectId, String binding) {
        return subjectId != null && binding != null && binding.matches("[a-f0-9]{64}")
                && resolveHash(binding).filter(actor -> subjectId.equals(actor.user().id())
                && actor.externalAccount().source().name().equalsIgnoreCase(mode)).isPresent();
    }

    private Optional<AuthenticatedUser> resolveHash(String hash) {
        Instant now = clock.instant();
        return sessions.findByTokenHash(hash)
                .filter(session -> session.isUsableAt(now))
                .flatMap(session -> users.findById(session.userId())
                        .filter(user -> user.isActive() && user.id().equals(session.userId()))
                        .flatMap(user -> accountLinks.findByUserId(user.id())
                                .filter(link -> bindings.current(session.tokenHash(), link))
                                .map(link -> new AuthenticatedUser(user, link, session))));
    }

    @Override
    @Transactional
    public void logout(String sessionToken) {
        if (!isTokenShapeValid(sessionToken)) {
            return;
        }
        Instant now = Instant.now(clock);
        sessions.findByTokenHash(tokenHashes.hash(sessionToken))
                .map(session -> session.revoke(now))
                .ifPresent(sessions::save);
    }

    private boolean isTokenShapeValid(String token) {
        return token != null && !token.isBlank() && token.length() <= MAX_TOKEN_LENGTH;
    }
}
