package com.unibio.integration.adapter.out.upstream.pulse;

import com.unibio.integration.domain.exception.InvalidQrCodeException;
import com.unibio.integration.domain.model.AttendanceQrToken;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PulseQrParserTests {

    private static final String TOKEN = "5f123f84-20c4-4ca2-9f62-99f9f5750001";

    private PulseQrParser parser;

    @BeforeEach
    void setUp() {
        parser = new PulseQrParser(new PulseProperties());
    }

    @Test
    void parsesRawUuid() {
        AttendanceQrToken result = parser.parse(TOKEN);

        assertThat(result.value()).isEqualTo(TOKEN);
    }

    @Test
    void parsesAllowedHttpsUrl() {
        AttendanceQrToken result = parser.parse("https://pulse.mirea.ru/selfapprove?token=" + TOKEN);

        assertThat(result.value()).isEqualTo(TOKEN);
    }

    @Test
    void parsesAllowedUrlWithoutScheme() {
        AttendanceQrToken result = parser.parse("pulse.mirea.ru/selfapprove?token=" + TOKEN);

        assertThat(result.value()).isEqualTo(TOKEN);
    }

    @Test
    void rejectsForeignHostAndLookalike() {
        assertThatThrownBy(() -> parser.parse("https://example.com/selfapprove?token=" + TOKEN))
                .isInstanceOf(InvalidQrCodeException.class);
        assertThatThrownBy(() -> parser.parse("https://pulse.mirea.ru.example.com/selfapprove?token=" + TOKEN))
                .isInstanceOf(InvalidQrCodeException.class);
    }

    @Test
    void rejectsHttpAndUserInfo() {
        assertThatThrownBy(() -> parser.parse("http://pulse.mirea.ru/selfapprove?token=" + TOKEN))
                .isInstanceOf(InvalidQrCodeException.class);
        assertThatThrownBy(() -> parser.parse("https://user@pulse.mirea.ru/selfapprove?token=" + TOKEN))
                .isInstanceOf(InvalidQrCodeException.class);
    }

    @Test
    void rejectsMissingDuplicateAndInvalidTokens() {
        assertThatThrownBy(() -> parser.parse("https://pulse.mirea.ru/selfapprove"))
                .isInstanceOf(InvalidQrCodeException.class);
        assertThatThrownBy(() -> parser.parse(
                "https://pulse.mirea.ru/selfapprove?token=" + TOKEN + "&token=" + TOKEN))
                .isInstanceOf(InvalidQrCodeException.class);
        assertThatThrownBy(() -> parser.parse("https://pulse.mirea.ru/selfapprove?token=not-a-uuid"))
                .isInstanceOf(InvalidQrCodeException.class);
    }
}

