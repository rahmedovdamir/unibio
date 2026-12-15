package com.unibio.integration.adapter.out.upstream.pulse;

import com.unibio.integration.adapter.out.upstream.pulse.grpc.GrpcWebCodec;
import com.unibio.integration.adapter.out.upstream.pulse.proto.SelfApproveAttendanceCodec;
import com.unibio.integration.domain.model.AttendanceDispatchResult;
import com.unibio.integration.domain.model.AttendanceQrToken;
import com.unibio.integration.domain.model.AttendanceResultCode;
import com.unibio.integration.domain.model.ExternalSession;
import com.unibio.integration.domain.model.IntegrationSource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.stream.Collectors;

@Component
public class PulseAttendanceClient {

    private static final String SELF_APPROVE_PATH =
            "/rtu_tc.attendance.api.AttendanceService/SelfApproveAttendanceThroughQRCode";

    private final PulseProperties properties;
    private final HttpClient httpClient;
    private final URI selfApproveUri;

    public PulseAttendanceClient(PulseProperties properties) {
        this.properties = properties;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(properties.getConnectTimeout())
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        String baseUrl = properties.getBaseUrl().toString().replaceAll("/+$", "");
        this.selfApproveUri = URI.create(baseUrl + SELF_APPROVE_PATH);
    }

    public AttendanceDispatchResult selfApprove(AttendanceQrToken token, ExternalSession session) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(selfApproveUri)
                .timeout(properties.getRequestTimeout())
                .header("Content-Type", "application/grpc-web+proto")
                .header("X-Grpc-Web", "1")
                .header("X-Requested-With", "XMLHttpRequest")
                .header("Origin", origin())
                .header("Referer", origin() + "/")
                .header("Pulse-App-Type", properties.getAppType())
                .header("Pulse-App-Version", properties.getAppVersion())
                .header("Accept", "*/*")
                .POST(HttpRequest.BodyPublishers.ofByteArray(
                        GrpcWebCodec.frame(SelfApproveAttendanceCodec.encodeToken(token.value()))));

        String cookies = session.credentials().entrySet().stream()
                .filter(entry -> isHttpCookie(entry.getKey()))
                .map(entry -> entry.getKey() + "=" + entry.getValue())
                .collect(Collectors.joining("; "));
        if (!cookies.isBlank()) {
            builder.header("Cookie", cookies);
        }
        String accessToken = session.credentials().get("access_token");
        if (accessToken != null && !accessToken.isBlank()) {
            builder.header("Authorization", "Bearer " + accessToken);
        }

        try {
            HttpResponse<byte[]> response = httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
            return mapResponse(response);
        } catch (IOException exception) {
            return unavailable();
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return unavailable();
        } catch (RuntimeException exception) {
            return AttendanceDispatchResult.unknown(
                    IntegrationSource.PULSE,
                    AttendanceResultCode.UNKNOWN,
                    "Не удалось определить результат отметки. Требуется сверка");
        }
    }

    private AttendanceDispatchResult mapResponse(HttpResponse<byte[]> response) {
        int httpStatus = response.statusCode();
        if (httpStatus == 401 || httpStatus == 403) {
            return AttendanceDispatchResult.rejected(
                    IntegrationSource.PULSE,
                    AttendanceResultCode.SESSION_EXPIRED,
                    "Сессия МИРЭА истекла. Требуется повторный вход");
        }
        if (httpStatus == 429) {
            return AttendanceDispatchResult.rejected(
                    IntegrationSource.PULSE,
                    AttendanceResultCode.RATE_LIMITED,
                    "МИРЭА ограничил частоту запросов");
        }
        if (httpStatus >= 500) {
            return unavailable();
        }
        if (httpStatus != 200) {
            return AttendanceDispatchResult.rejected(
                    IntegrationSource.PULSE,
                    AttendanceResultCode.UPSTREAM_REJECTED,
                    "МИРЭА отклонил запрос на отметку");
        }

        if (looksLikeLoginPage(response.body())) {
            return AttendanceDispatchResult.rejected(
                    IntegrationSource.PULSE,
                    AttendanceResultCode.SESSION_EXPIRED,
                    "Сессия МИРЭА истекла. Требуется повторный вход");
        }

        String contentType = response.headers().firstValue("Content-Type").orElse("");
        GrpcWebCodec.GrpcWebResponse grpcResponse = GrpcWebCodec.decode(response.body(), contentType);
        String grpcStatus = response.headers().firstValue("grpc-status")
                .orElseGet(() -> grpcResponse.trailers().getOrDefault("grpc-status", "0"));
        if (!"0".equals(grpcStatus)) {
            return mapGrpcError(grpcStatus);
        }
        if (grpcResponse.messages().isEmpty()) {
            return AttendanceDispatchResult.unknown(
                    IntegrationSource.PULSE,
                    AttendanceResultCode.UNKNOWN,
                    "Пустой ответ МИРЭА. Требуется сверка результата");
        }

        SelfApproveAttendanceCodec.SelfApproveResponse result =
                SelfApproveAttendanceCodec.decode(grpcResponse.firstMessage());
        if (Boolean.TRUE.equals(result.approved())) {
            return AttendanceDispatchResult.confirmed(
                    IntegrationSource.PULSE,
                    result.lessonId(),
                    "Посещаемость подтверждена МИРЭА");
        }
        if (Boolean.FALSE.equals(result.approved())) {
            return AttendanceDispatchResult.rejected(
                    IntegrationSource.PULSE,
                    AttendanceResultCode.ATTENDANCE_NOT_OPEN,
                    safeMessage(result.reason(), "Отметка пока недоступна"));
        }
        return AttendanceDispatchResult.unknown(
                IntegrationSource.PULSE,
                AttendanceResultCode.UNKNOWN,
                "Неизвестный ответ МИРЭА. Требуется сверка результата");
    }

    private AttendanceDispatchResult mapGrpcError(String status) {
        if ("7".equals(status) || "16".equals(status)) {
            return AttendanceDispatchResult.rejected(
                    IntegrationSource.PULSE,
                    AttendanceResultCode.SESSION_EXPIRED,
                    "Сессия МИРЭА истекла. Требуется повторный вход");
        }
        if ("8".equals(status)) {
            return AttendanceDispatchResult.rejected(
                    IntegrationSource.PULSE,
                    AttendanceResultCode.RATE_LIMITED,
                    "МИРЭА ограничил частоту запросов");
        }
        return AttendanceDispatchResult.unknown(
                IntegrationSource.PULSE,
                AttendanceResultCode.UNKNOWN,
                "Результат gRPC-запроса неизвестен. Требуется сверка");
    }

    private AttendanceDispatchResult unavailable() {
        return AttendanceDispatchResult.unknown(
                IntegrationSource.PULSE,
                AttendanceResultCode.UPSTREAM_UNAVAILABLE,
                "МИРЭА недоступен. Результат запроса неизвестен, автоматический повтор запрещён");
    }

    private String origin() {
        URI base = properties.getBaseUrl();
        String port = base.getPort() == -1 ? "" : ":" + base.getPort();
        return base.getScheme() + "://" + base.getHost() + port;
    }

    private static boolean isHttpCookie(String name) {
        return !name.startsWith("__")
                && !java.util.Set.of("access_token", "refresh_token", "token_type", "expires_in").contains(name);
    }

    private static boolean looksLikeLoginPage(byte[] body) {
        String preview = new String(body, 0, Math.min(body.length, 300), StandardCharsets.UTF_8).toLowerCase();
        return preview.contains("<html") || preview.contains("keycloak") || preview.contains("signin");
    }

    private static String safeMessage(String value, String fallback) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        String sanitized = value.replaceAll("\\p{Cntrl}", " ").trim();
        return sanitized.substring(0, Math.min(sanitized.length(), 500));
    }
}
