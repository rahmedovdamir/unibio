package com.unibio.attendance;

import com.unibio.attendance.application.AttemptTransactions;
import com.unibio.attendance.application.port.AttemptRepository;
import com.unibio.attendance.domain.Actor;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class ReadOnlyModeTests {
    @Test void readOnlyModeAllowsScheduleAndRejectsAttendanceBeforeAnyRepositoryWrite() {
        var repository = mock(AttemptRepository.class);
        var transactions = new AttemptTransactions(repository, Clock.systemUTC());
        ReflectionTestUtils.setField(transactions, "readOnly", true);
        for (String source : new String[]{"MOCK", "PULSE"}) {
            var actor = new Actor(UUID.randomUUID(), "a".repeat(64), Instant.now().plusSeconds(60), source, "fixture-session");
            assertThatCode(() -> transactions.requireScheduleActor(actor)).doesNotThrowAnyException();
            assertThatThrownBy(() -> transactions.requireActor(actor)).hasMessage("FORBIDDEN");
        }
        verifyNoInteractions(repository);
    }
}
