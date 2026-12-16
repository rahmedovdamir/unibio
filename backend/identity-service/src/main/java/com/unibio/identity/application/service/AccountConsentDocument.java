package com.unibio.identity.application.service;

import com.unibio.identity.application.port.out.TokenHashPort;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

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
    private final TokenHashPort hashes;

    public String hash() {
        return hashes.hash(TEXT);
    }

    public void verify(boolean accepted, String version, String hash) {
        if (!accepted || !VERSION.equals(version) || !hash().equals(hash)) {
            throw new IllegalArgumentException("Current account consent is required");
        }
    }
}
