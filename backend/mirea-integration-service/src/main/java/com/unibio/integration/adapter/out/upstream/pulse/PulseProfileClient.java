package com.unibio.integration.adapter.out.upstream.pulse;

import com.google.protobuf.CodedInputStream;
import com.google.protobuf.StringValue;
import com.unibio.integration.adapter.out.upstream.pulse.grpc.GrpcWebCodec;
import com.unibio.integration.adapter.out.upstream.pulse.wire.PulseProfileWire;
import com.unibio.integration.domain.exception.UniversityIdentityException;

import java.io.IOException;
import java.util.Optional;

// Строгий codec профиля. Transport задаёт изолированную университетскую сессию.
final class PulseProfileClient {
    static final int MAX_BYTES = 128 * 1024;
    private static final String ORIGIN = "https://pulse.mirea.ru";
    private final Transport transport;

    PulseProfileClient(Transport transport) {
        this.transport = transport;
    }

    Optional<Profile> getMeInfo() {
        var request = PulseProfileWire.Request.newBuilder().setAppUrl(ORIGIN)
                .setLogourUrl(StringValue.of(ORIGIN)).build();
        try {
            Reply reply = transport.post(GrpcWebCodec.frame(request.toByteArray()));
            if (reply.status() != 200 || reply.body().length > MAX_BYTES
                    || !("application/grpc-web".equalsIgnoreCase(reply.type())
                    || "application/grpc-web+proto".equalsIgnoreCase(reply.type()))) {
                throw new UniversityIdentityException();
            }
            byte[] unary = GrpcWebCodec.strictUnary(reply.body());
            // Protobuf обычно оставляет последнюю ветвь oneof. Любая неоднозначность
            // идентификатора на границе доверия должна завершить проверку отказом.
            checkIdentityPath(CodedInputStream.newInstance(unary), 0);
            var result = PulseProfileWire.Response.parseFrom(unary);
            if (result.hasNotAuthorized()) return Optional.empty();
            var user = result.getAuthorized().getUser();
            String subject = user.getUserId();
            if (subject.isBlank() || subject.length() > 512 || !subject.equals(subject.strip())
                    || subject.chars().anyMatch(Character::isISOControl)) {
                throw new UniversityIdentityException();
            }
            String firstname = attribute(user.getFirstname(), 200);
            String lastname = attribute(user.getLastname(), 200);
            String middlename = attribute(user.hasMiddlename() ? user.getMiddlename().getValue() : "", 200);
            String email = attribute(user.getEmail(), 320);
            String displayName = java.util.stream.Stream.of(lastname, firstname, middlename)
                    .filter(value -> !value.isEmpty()).collect(java.util.stream.Collectors.joining(" "));
            return Optional.of(new Profile("urn:unibio:provider:pulse", subject, displayName, email,
                    user.hasPhotoUrl() ? user.getPhotoUrl() : ""));
        } catch (IOException | RuntimeException ignored) {
            // Исключения protobuf/HTTP могут включать фрагменты ответа.
            throw new UniversityIdentityException();
        }
    }

    private static void checkIdentityPath(CodedInputStream input, int depth) throws IOException {
        boolean seen = false;
        for (int tag; (tag = input.readTag()) != 0; ) {
            int field = tag >>> 3;
            if (field == 1 || (depth == 0 && field == 2)) {
                if (seen || (tag & 7) != 2) throw new UniversityIdentityException();
                seen = true;
                byte[] value = input.readByteArray();
                if (field == 1 && depth < 2) checkIdentityPath(CodedInputStream.newInstance(value), depth + 1);
            } else if (!input.skipField(tag)) {
                throw new UniversityIdentityException();
            }
        }
        if (!seen) throw new UniversityIdentityException();
    }

    private static String attribute(String value, int maximum) {
        if (value.length() > maximum || value.chars().anyMatch(Character::isISOControl)) {
            throw new UniversityIdentityException();
        }
        return value.strip();
    }

    interface Transport {
        Reply post(byte[] request) throws IOException;
    }

    record Reply(int status, String type, byte[] body) {}

    record Profile(String issuer, String externalSubject, String displayName, String email, String photoUrl) {
        @Override public String toString() { return "Profile[REDACTED]"; }
    }
}
