package com.unibio.attendance.application;

import com.unibio.attendance.application.port.UniversityAttendancePort;
import com.unibio.attendance.application.port.VerificationPort;
import com.unibio.attendance.domain.Actor;
import com.unibio.attendance.domain.Attempt;
import com.unibio.attendance.domain.AttendanceException;
import lombok.RequiredArgsConstructor;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import org.springframework.stereotype.Service;

import java.util.UUID;

import static com.unibio.attendance.domain.AttendanceException.Code.*;

@Service
@RequiredArgsConstructor
public class AttendanceService {
    private final AttemptTransactions transactions;
    private final VerificationPort verification;
    private final UniversityAttendancePort university;
    private final ObservationRegistry observations;

    public record Started(Attempt attempt, String challenge) {
        @Override public String toString() { return "Started[attempt=" + attempt.id() + "]"; }
    }
    public Started start(Actor actor, String key, String qr) {
        transactions.requireActor(actor);
        requireQr(qr);
        if (key == null || !key.matches("[A-Za-z0-9_-]{1,128}")) throw new AttendanceException(INVALID_REQUEST);
        var attempt = transactions.replay(actor, key, qr).orElseGet(() ->
                transactions.prepare(actor, key, qr, university.validateQr(qr)));
        if (!"WAITING_BIOMETRIC".equals(attempt.state())) return new Started(attempt, null);
        var challenge = verification.create(actor, attempt);
        attempt = transactions.attach(actor, attempt.id(), challenge);
        return new Started(attempt, "WAITING_BIOMETRIC".equals(attempt.state()) ? challenge.challenge() : null);
    }
    public Attempt status(Actor actor, UUID id) { return transactions.status(actor, id); }
    public Attempt confirm(Actor actor, UUID id, String grantRef, String qr) {
        var observation = Observation.start("unibio.attendance.confirm", observations);
        try (var scope = observation.openScope()) {
            var result = confirmAttempt(actor, id, grantRef, qr);
            String state = switch (result.state()) {
                case "CONFIRMED", "REJECTED", "UNKNOWN", "EXPIRED", "CANCELLED" -> result.state();
                default -> "pending";
            };
            observation.lowCardinalityKeyValue("outcome", state);
            return result;
        } catch (AttendanceException rejected) {
            observation.lowCardinalityKeyValue("outcome", "denied");
            throw rejected;
        } catch (RuntimeException error) {
            // Не передаём детали SQL/других исключений в трассировку.
            observation.lowCardinalityKeyValue("outcome", "error");
            throw error;
        } finally {
            observation.stop();
        }
    }

    private Attempt confirmAttempt(Actor actor, UUID id, String grantRef, String qr) {
        requireQr(qr);
        if (grantRef == null || !grantRef.matches("[A-Za-z0-9_-]{43}")) throw new AttendanceException(INVALID_REQUEST);
        var reservation = transactions.reserve(actor, id, qr);
        var attempt = reservation.attempt();
        if (!reservation.acquired()) return attempt;
        VerificationPort.Dispatch dispatch;
        try { dispatch = verification.consume(actor, attempt, grantRef); }
        catch (AttendanceException exception) {
            return transactions.authorizationFailed(actor, id, exception.code() == DEPENDENCY_UNAVAILABLE, exception.code().name());
        } catch (RuntimeException exception) {
            return transactions.authorizationFailed(actor, id, true, "AUTHORIZATION_UNKNOWN");
        }
        if (!transactions.beginDispatch(actor, id, dispatch.expiresAt())) return transactions.status(actor, id);
        UniversityAttendancePort.Result result;
        try { result = university.submit(attempt, qr, dispatch.assertion()); }
        catch (RuntimeException exception) { result = new UniversityAttendancePort.Result("UNKNOWN", "DISPATCH_UNKNOWN", null); }
        return transactions.finish(actor, id, result);
    }
    private static void requireQr(String qr) {
        if (qr == null || qr.isBlank() || qr.length() > 4096) throw new AttendanceException(INVALID_QR_FORMAT);
    }
}
