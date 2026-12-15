package com.unibio.integration.adapter.out.upstream.pulse.proto;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

class SelfApproveAttendanceCodecTests {

    private static final String TOKEN = "5f123f84-20c4-4ca2-9f62-99f9f5750001";

    @Test
    void encodesTokenAsFirstStringField() {
        byte[] encoded = SelfApproveAttendanceCodec.encodeToken(TOKEN);

        assertThat(encoded).startsWith(0x0a, 0x24);
        assertThat(new String(encoded, 2, encoded.length - 2, StandardCharsets.UTF_8)).isEqualTo(TOKEN);
    }

    @Test
    void decodesWrappedBoolean() {
        SelfApproveAttendanceCodec.SelfApproveResponse response =
                SelfApproveAttendanceCodec.decode(new byte[] {0x0a, 0x02, 0x08, 0x01});

        assertThat(response.approved()).isTrue();
    }

    @Test
    void decodesNotYetReason() {
        byte[] nested = stringField(1, "Отметка ещё не открыта");
        byte[] response = lengthDelimitedField(1, nested);

        SelfApproveAttendanceCodec.SelfApproveResponse result = SelfApproveAttendanceCodec.decode(response);

        assertThat(result.approved()).isFalse();
        assertThat(result.reason()).isEqualTo("Отметка ещё не открыта");
    }

    @Test
    void decodesApprovedLesson() {
        byte[] response = lengthDelimitedField(2, stringField(1, "lesson-123"));

        SelfApproveAttendanceCodec.SelfApproveResponse result = SelfApproveAttendanceCodec.decode(response);

        assertThat(result.approved()).isTrue();
        assertThat(result.lessonId()).isEqualTo("lesson-123");
    }

    private static byte[] stringField(int number, String value) {
        return lengthDelimitedField(number, value.getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] lengthDelimitedField(int number, byte[] value) {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        output.write((number << 3) | 2);
        output.write(value.length);
        output.writeBytes(value);
        return output.toByteArray();
    }
}

