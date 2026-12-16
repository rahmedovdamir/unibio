package com.unibio.identity.application.service;

import com.unibio.identity.application.model.AuthenticatedUser;
import com.unibio.identity.application.port.in.LogoutUseCase;
import com.unibio.identity.application.port.in.ResolveSessionUseCase;
import com.unibio.identity.application.port.out.ExternalAccountLinkRepository;
import com.unibio.identity.application.port.out.LocalSessionRepository;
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

    private static final int MAX_TOKEN_LENGTH = 128;

    private final LocalSessionRepository sessions;
    private final UserRepository users;
    private final ExternalAccountLinkRepository accountLinks;
    private final TokenHashPort tokenHashes;
    private final Clock clock;

    @Override
    @Transactional(readOnly = true)
    public Optional<AuthenticatedUser> resolve(String sessionToken) {
        if (!isTokenShapeValid(sessionToken)) {
            return Optional.empty();
        }
        Instant now = Instant.now(clock);
        return sessions.findByTokenHash(tokenHashes.hash(sessionToken))
                .filter(session -> session.isUsableAt(now))
                .flatMap(session -> users.findById(session.userId())
                        .filter(user -> user.isActive() && user.id().equals(session.userId()))
                        .flatMap(user -> accountLinks.findByUserId(user.id())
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
