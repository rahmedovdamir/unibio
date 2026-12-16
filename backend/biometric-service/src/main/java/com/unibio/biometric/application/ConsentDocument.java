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
    private final ChallengeTokens tokens;
    public String hash() { return tokens.hash(TEXT); }
    public void verify(boolean accepted, String version, String hash) {
        if (!accepted || !VERSION.equals(version) || !hash().equals(hash)) throw new BiometricException(INVALID_CONSENT);
    }
}
