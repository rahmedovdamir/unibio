package com.unibio.integration.adapter.out.upstream.pulse;

import com.unibio.integration.domain.exception.InvalidQrCodeException;
import com.unibio.integration.domain.model.AttendanceQrToken;
import com.unibio.integration.application.port.out.AttendanceQrParserPort;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

@Component
@RequiredArgsConstructor
public class PulseQrParser implements AttendanceQrParserPort {

    private final PulseProperties properties;

    public AttendanceQrToken parse(String qrData) {
        if (qrData == null || qrData.isBlank()) {
            throw new InvalidQrCodeException("QR-код посещаемости пуст");
        }
        String value = qrData.trim();
        try {
            return new AttendanceQrToken(value);
        } catch (InvalidQrCodeException ignored) {
        }

        try {
            if (value.regionMatches(true, 0, "http://", 0, "http://".length())) {
                throw new InvalidQrCodeException("QR-код посещаемости должен использовать HTTPS");
            }
            URI uri = URI.create(value.matches("(?i)^https://.*") ? value : "https://" + value);
            validateUri(uri);
            List<String> tokens = new ArrayList<>();
            String query = uri.getRawQuery();
            if (query != null) {
                for (String parameter : query.split("&")) {
                    String[] parts = parameter.split("=", 2);
                    String name = URLDecoder.decode(parts[0], StandardCharsets.UTF_8);
                    if ("token".equals(name) && parts.length == 2) {
                        tokens.add(URLDecoder.decode(parts[1], StandardCharsets.UTF_8));
                    }
                }
            }
            if (tokens.size() != 1) {
                throw new InvalidQrCodeException("QR-код должен содержать один токен посещаемости");
            }
            return new AttendanceQrToken(tokens.get(0));
        } catch (InvalidQrCodeException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new InvalidQrCodeException("Некорректный QR-код посещаемости МИРЭА", exception);
        }
    }

    private void validateUri(URI uri) {
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
        boolean valid = "https".equalsIgnoreCase(uri.getScheme())
                && uri.getUserInfo() == null
                && (uri.getPort() == -1 || uri.getPort() == 443)
                && properties.getAllowedHosts().contains(host);
        if (!valid) {
            throw new InvalidQrCodeException("QR-код не относится к разрешённому сервису посещаемости МИРЭА");
        }
    }
}

