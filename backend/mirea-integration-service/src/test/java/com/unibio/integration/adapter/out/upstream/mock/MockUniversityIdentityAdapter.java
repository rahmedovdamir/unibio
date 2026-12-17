package com.unibio.integration.adapter.out.upstream.mock;

import com.unibio.integration.application.port.in.CompleteUniversityLoginCommand;
import com.unibio.integration.application.port.in.GetUniversityProfileQuery;
import com.unibio.integration.application.port.in.StartUniversityLoginCommand;
import com.unibio.integration.application.port.out.UniversityIdentityPort;
import com.unibio.integration.domain.exception.UniversityIdentityException;
import com.unibio.integration.domain.model.IntegrationSource;
import com.unibio.integration.domain.model.UniversityAuthorizationResponse;
import com.unibio.integration.domain.model.UniversityLoginStart;
import com.unibio.integration.domain.model.UniversityProfile;
import com.unibio.integration.domain.model.VerifiedUniversityIdentity;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.scheduling.annotation.Scheduled;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;

@Component
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "unibio.integration", name = "mode", havingValue = "mock", matchIfMissing = true)
public class MockUniversityIdentityAdapter implements UniversityIdentityPort {

    private final MockUniversityIdentityProperties properties;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();
    private final Map<String, PendingLogin> pendingByRequest = new HashMap<>();
    private final Map<String, PendingLogin> pendingByCodeHash = new HashMap<>();
    private final Map<String, ProfileReference> profilesByReference = new HashMap<>();

    @Override
    public synchronized UniversityLoginStart start(StartUniversityLoginCommand command) {
        if (!properties.getAllowedRedirectUris().contains(command.redirectUri())) {
            throw new UniversityIdentityException();
        }
        if (pendingByRequest.size() >= 4096) {
            purgeExpiredReferences();
            if (pendingByRequest.size() >= 4096) throw new UniversityIdentityException();
        }
        Instant expiresAt = Instant.now(clock).plus(properties.getAuthorizationCodeTtl());
        String requestId = randomToken();
        String code = randomToken();
        PendingLogin pending = new PendingLogin(
                requestId, code, digest(code), command.state(), command.redirectUri(), expiresAt);
        pendingByRequest.put(requestId, pending);
        pendingByCodeHash.put(pending.codeHash(), pending);
        String separator = properties.getAuthorizationEndpoint().getQuery() == null ? "?" : "&";
        return new UniversityLoginStart(
                properties.getAuthorizationEndpoint() + separator + "request=" + requestId,
                expiresAt);
    }

    @Override
    public synchronized UniversityAuthorizationResponse authorizationResponse(String requestId) {
        PendingLogin pending = pendingByRequest.get(requestId);
        if (pending == null) {
            throw new UniversityIdentityException();
        }
        if (!Instant.now(clock).isBefore(pending.expiresAt())) {
            remove(pending);
            throw new UniversityIdentityException();
        }
        return new UniversityAuthorizationResponse(
                pending.redirectUri(), pending.authorizationCode(), pending.state());
    }

    @Override
    public synchronized VerifiedUniversityIdentity complete(CompleteUniversityLoginCommand command) {
        PendingLogin pending = pendingByCodeHash.remove(digest(command.authorizationCode()));
        if (pending == null) {
            throw new UniversityIdentityException();
        }
        pendingByRequest.remove(pending.requestId());
        if (!Instant.now(clock).isBefore(pending.expiresAt())
                || !MessageDigest.isEqual(
                        pending.state().getBytes(StandardCharsets.UTF_8),
                        command.state().getBytes(StandardCharsets.UTF_8))
                || !pending.redirectUri().equals(command.redirectUri())) {
            throw new UniversityIdentityException();
        }

        if (profilesByReference.size() >= 4096) {
            purgeExpiredReferences();
            if (profilesByReference.size() >= 4096) throw new UniversityIdentityException();
        }
        String profileReference = randomToken();
        profilesByReference.put(profileReference, new ProfileReference(
                properties.getIssuer(),
                properties.getExternalSubject(),
                Instant.now(clock).plus(properties.getProfileReferenceTtl())));
        return new VerifiedUniversityIdentity(
                properties.getIssuer(),
                properties.getExternalSubject(),
                profileReference,
                IntegrationSource.MOCK);
    }

    @Override
    public synchronized UniversityProfile getProfile(GetUniversityProfileQuery query) {
        ProfileReference reference = profilesByReference.remove(query.profileReference());
        if (reference == null || !Instant.now(clock).isBefore(reference.expiresAt())
                || !reference.issuer().equals(query.issuer())
                || !reference.externalSubject().equals(query.externalSubject())) {
            throw new UniversityIdentityException();
        }
        return new UniversityProfile(properties.getDisplayName(), IntegrationSource.MOCK);
    }

    @Scheduled(initialDelay = 30_000, fixedDelay = 30_000)
    synchronized void purgeExpiredReferences() {
        Instant now = clock.instant();
        // Лимит ёмкости не даёт scanned map занять неограниченное время.
        pendingByRequest.values().stream().filter(p -> !now.isBefore(p.expiresAt())).limit(128).toList().forEach(this::remove);
        profilesByReference.entrySet().stream().filter(e -> !now.isBefore(e.getValue().expiresAt())).limit(128)
                .map(Map.Entry::getKey).toList().forEach(profilesByReference::remove);
    }

    private void remove(PendingLogin pending) {
        pendingByRequest.remove(pending.requestId());
        pendingByCodeHash.remove(pending.codeHash());
    }

    private String randomToken() {
        byte[] value = new byte[32];
        random.nextBytes(value);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value);
    }

    private static String digest(String value) {
        try {
            return Base64.getUrlEncoder().withoutPadding().encodeToString(
                    MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is required", exception);
        }
    }

    private record PendingLogin(
            String requestId,
            String authorizationCode,
            String codeHash,
            String state,
            URI redirectUri,
            Instant expiresAt) {
    }

    private record ProfileReference(String issuer, String externalSubject, Instant expiresAt) {
    }
}
