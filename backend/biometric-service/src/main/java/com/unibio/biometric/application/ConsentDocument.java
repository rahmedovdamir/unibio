package com.unibio.biometric.application;

import com.unibio.biometric.application.port.ChallengeTokens;
import com.unibio.biometric.domain.BiometricException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import static com.unibio.biometric.domain.BiometricException.Code.INVALID_CONSENT;

@Component
@RequiredArgsConstructor
public class ConsentDocument {
    public static final String VERSION = "mock-biometric-v1";
    public static final String TEXT = """
            Тестовое согласие UniBio для синтетического контура.
            Разрешаю получение синтетического изображения из mock Integration, формирование
            и зашифрованное хранение тестового вектора и сравнение синтетических кадров
            для регистрации и проверки сценария отметки посещаемости в течение одного года.
            Согласие можно отозвать в UniBio: шаблон блокируется, его криптоматериал удаляется.
            Это демонстрационная запись оформления, а не подписанное согласие на обработку
            реальных биометрических персональных данных. Реальные фотографии ею не разрешены.
            """;
    private static final String LOCAL_TEXT = """
            Согласие на обработку биометрических данных в учебном проекте UniBio

            Разрешаю UniBio получить моё фото из системы МИРЭА и кадры с камеры,
            вычислить и хранить зашифрованный биометрический шаблон для подтверждения
            моей личности при регистрации и проверке посещения занятий.
            Фото и кадры используются для вычислений без постоянного хранения исходных изображений.
            Согласие действует один год или до отзыва. Отозвать его можно в разделе
            «Данные»: текущий шаблон блокируется, его криптоматериал удаляется.
            Отзыв не отменяет ранее подтверждённые операции.
            Подтверждение оформляется галочкой и серверной записью версии текста и времени.
            """;
    private final ChallengeTokens tokens;
    @org.springframework.beans.factory.annotation.Value("${MIREA_AUTH_MODE:pulse}")
    private String mode = "mock";
    @org.springframework.beans.factory.annotation.Value("${BIOMETRIC_CONSENT_FILE:}")
    private String file = "";
    @org.springframework.beans.factory.annotation.Value("${BIOMETRIC_CONSENT_VERSION:}")
    private String configuredVersion = "";
    private String text = TEXT;

    @jakarta.annotation.PostConstruct
    void initialize() throws java.io.IOException {
        if (!"pulse".equals(mode)) return;
        if (file.isBlank()) {
            text = LOCAL_TEXT;
            configuredVersion = "biometric-local-v1";
            return;
        }
        if (!configuredVersion.matches("[A-Za-z0-9._-]{1,100}") || configuredVersion.startsWith("mock")) {
            throw new IllegalStateException("Invalid biometric consent version");
        }
        try (var input = java.nio.file.Files.newInputStream(java.nio.file.Path.of(file))) {
            byte[] bytes = input.readNBytes(65537);
            if (bytes.length > 65536) throw new IllegalStateException("Biometric consent is too large");
            text = java.nio.charset.StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString();
        }
        if (text.isBlank()) throw new IllegalStateException("Biometric consent is empty");
    }
    public String source() { return "pulse".equals(mode) ? "PULSE" : "MOCK"; }
    public String version() { return "pulse".equals(mode) ? configuredVersion : VERSION; }
    public String text() {
        if (text.isBlank()) throw new BiometricException(com.unibio.biometric.domain.BiometricException.Code.DEPENDENCY_UNAVAILABLE);
        return text;
    }
    public String hash() { return tokens.hash(text()); }
    public void verify(boolean accepted, String version, String hash) {
        if (!accepted || !version().equals(version) || !hash().equals(hash)) throw new BiometricException(INVALID_CONSENT);
    }
}
