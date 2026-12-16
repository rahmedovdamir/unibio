package com.unibio.integration.application.service;

import com.unibio.integration.adapter.out.upstream.pulse.PulseProperties;
import com.unibio.integration.adapter.out.upstream.pulse.PulseQrParser;
import com.unibio.integration.domain.exception.InvalidQrCodeException;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.*;

class AttendanceQrValidationServiceTests {
    private final AttendanceQrValidationService service = new AttendanceQrValidationService(new PulseQrParser(new PulseProperties()));
    private static final String TOKEN = "5f123f84-20c4-4ca2-9f62-99f9f5750001";

    @Test void fingerprintsCanonicalTokenWithoutKeepingQrRepresentation() {
        String hash = service.fingerprint(TOKEN);
        assertThat(hash).hasSize(64).doesNotContain(TOKEN);
        assertThat(service.fingerprint(TOKEN.toUpperCase())).isEqualTo(hash);
        assertThat(service.fingerprint("https://pulse.mirea.ru/selfapprove?token=" + TOKEN)).isEqualTo(hash);
    }
    @Test void rejectsInvalidOversizedAndForeignUrls() {
        for (String qr : new String[]{"invalid", "x".repeat(4097), "http://pulse.mirea.ru/?token=" + TOKEN,
                "https://example.com/?token=" + TOKEN, "https://pulse.mirea.ru/?token=" + TOKEN + "&token=" + TOKEN}) {
            assertThatThrownBy(() -> service.fingerprint(qr)).isInstanceOf(InvalidQrCodeException.class);
        }
    }
}
