package com.unibio.identity.application.service;

import com.unibio.identity.application.port.out.TokenHashPort;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import java.nio.charset.StandardCharsets;

@Component
@RequiredArgsConstructor
public class AccountConsentDocument {
    public static final String VERSION = "mock-account-v1";
    public static final String TEXT = """
            Тестовое согласие UniBio — только синтетический mock-контур.
            Разрешаю обработку тестового идентификатора, имени и локальной сессии
            для входа и работы в UniBio в течение одного года с момента оформления.
            Пароль и код MFA используются только для текущего запроса и не сохраняются.
            Согласие не разрешает получение фото или обработку биометрии.
            Это демонстрационный документ; для реального контура нужен утверждённый текст оператора.
            """;
    private static final String LOCAL_TEXT = """
            Согласие на обработку данных аккаунта в учебном проекте UniBio

            Разрешаю UniBio использовать идентификатор моего аккаунта МИРЭА, имя,
            электронную почту и данные внешней сессии для входа в кабинет и получения
            моего расписания. Внешняя сессия хранится в зашифрованном виде.
            Пароль и код подтверждения используются только во время входа и не сохраняются.
            Согласие действует один год или до отзыва. При отзыве доступ к аккаунту
            через UniBio прекращается. Выход завершает текущую локальную сессию.
            Биометрическая обработка требует отдельного согласия.
            """;
    private final TokenHashPort hashes;

    @org.springframework.beans.factory.annotation.Value("${unibio.integration.client.auth-mode:mock}")
    private String mode = "mock";
    @org.springframework.beans.factory.annotation.Value("${PULSE_ACCOUNT_CONSENT_FILE:}")
    private String documentFile = "";
    @org.springframework.beans.factory.annotation.Value("${PULSE_ACCOUNT_CONSENT_VERSION:}")
    private String documentVersion = "";
    private String text = TEXT;

    @jakarta.annotation.PostConstruct
    void initialize() throws java.io.IOException {
        if (!"pulse".equals(mode)) return;
        if (documentFile.isBlank()) {
            text = LOCAL_TEXT;
            documentVersion = "account-local-v1";
            return;
        }
        if (!documentVersion.matches("[A-Za-z0-9._-]{1,100}") || documentVersion.startsWith("mock")) {
            throw new IllegalStateException("Invalid Pulse account consent version");
        }
        try (var input = java.nio.file.Files.newInputStream(java.nio.file.Path.of(documentFile))) {
            byte[] bytes = input.readNBytes(65537);
            if (bytes.length > 65536) throw new IllegalStateException("Account consent is too large");
            text = StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString();
        }
        if (text.isBlank()) throw new IllegalStateException("Account consent is empty");
    }

    public String version() { return "pulse".equals(mode) ? documentVersion : VERSION; }
    public String text() { return text; }
    public String source() { return "pulse".equals(mode) ? "PULSE" : "MOCK"; }
    public String hash() {
        return hashes.hash(text);
    }

    public void verify(boolean accepted, String version, String hash) {
        if (!accepted || !version().equals(version) || !hash().equals(hash)) {
            throw new IllegalArgumentException("Current account consent is required");
        }
    }
}
