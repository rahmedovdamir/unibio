package com.unibio.integration.application.service;

import com.unibio.integration.application.port.in.CredentialLoginUseCase;
import com.unibio.integration.application.port.out.PulseLoginFlow;
import com.unibio.integration.application.port.out.PulseLoginStore;
import com.unibio.integration.domain.exception.UniversityIdentityException;
import com.unibio.integration.domain.model.IntegrationSource;
import com.unibio.integration.domain.model.UniversityProfile;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;

@Service
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "unibio.integration.identity", name = "mode", havingValue = "pulse")
public class PulseCredentialLoginService implements CredentialLoginUseCase {
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(PulseCredentialLoginService.class);
    public static final String ISSUER = "urn:unibio:provider:pulse";
    private final PulseLoginStore store;
    private final PulseLoginFlow flow;

    @Override public LoginResult login(String reference, String binding, String login, String password) {
        validate(reference, binding);
        if (login == null || login.isBlank() || login.length() > 200
                || password == null || password.isBlank() || password.length() > 1024) throw new UniversityIdentityException();
        var claim = store.begin(hash(reference), binding, hash("pulse:" + login.strip().toLowerCase(Locale.ROOT)));
        return run(claim, () -> flow.login(login, password));
    }
    @Override public LoginResult completeMfa(String reference, String binding, String code) {
        validate(reference, binding);
        if (code == null || !code.matches("[0-9]{6}")) throw new UniversityIdentityException();
        var claim = store.claim(hash(reference), binding);
        return run(claim, () -> flow.complete(claim.context(), code));
    }
    private LoginResult run(PulseLoginStore.Claim claim, Supplier<PulseLoginFlow.Result> action) {
        PulseLoginFlow.Result result;
        try { result = action.get(); }
        catch (RuntimeException failure) { LOG.warn("Pulse login failed kind={}", failure.getClass().getSimpleName()); result = new PulseLoginFlow.Result(Status.FAILED, Map.of(), ""); }
        var completed = store.finish(claim, result);
        var reference = completed.reference();
        // Профиль не доказывает свежий MFA. Реальный step-up остаётся отдельной политикой.
        return new LoginResult(completed.status(), claim.expiresAt(), reference == null ? "" : ISSUER,
                reference == null ? "" : result.subject(), reference == null ? null :
                new UniversityProfile(displayName(result.context()), IntegrationSource.PULSE), reference, false);
    }
    private static String displayName(Map<String, String> context) {
        String value = context.getOrDefault("__pulse_display_name", "");
        return value.isBlank() ? "Пользователь МИРЭА" : value.substring(0, Math.min(200, value.length()));
    }
    @Override public Receipt bind(Bind command) { return store.bind(command); }
    private static void validate(String reference, String binding) {
        if (reference == null || !reference.matches("[A-Za-z0-9_-]{43}")
                || binding == null || !binding.matches("[0-9a-f]{64}")) throw new UniversityIdentityException();
    }
    public static String hash(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException("SHA-256 is required"); }
    }
}
