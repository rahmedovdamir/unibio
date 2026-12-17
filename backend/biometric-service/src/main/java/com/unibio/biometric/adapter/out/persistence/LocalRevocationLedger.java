package com.unibio.biometric.adapter.out.persistence;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unibio.biometric.application.port.BiometricRevocationLedger;
import com.unibio.biometric.domain.BiometricException;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static com.unibio.biometric.domain.BiometricException.Code.DEPENDENCY_UNAVAILABLE;

@Component
class LocalRevocationLedger implements BiometricRevocationLedger {
    private static final String HEADER = "UNIBIO-MOCK-LEDGER-1\n";
    private static final int CAP = 16 * 1024 * 1024;
    private static final int ENTRY_LIMIT = 1024;
    private final Map<UUID, List<Entry>> entries = new HashMap<>();
    private final ObjectMapper json;
    private final FileChannel channel;
    private volatile boolean ready;
    private volatile boolean ioFailed;

    LocalRevocationLedger(ObjectMapper json, @Value("${biometric.mode:local}") String mode,
                          @Value("${biometric.ledger-file:}") String configured,
                          @Value("${biometric.ledger-restore-required:false}") boolean restore,
                          @Value("${biometric.ledger-sha256:}") String expected) {
        this.json = json;
        if (configured.isBlank()) {
            if (restore || !expected.isBlank()) throw new IllegalStateException("Restore requires an independent mock revocation ledger");
            channel = null;
            ready = true;
            return;
        }
        if (!"local".equals(mode) || (restore && expected.isBlank()) || (!expected.isBlank() && !expected.matches("[0-9a-f]{64}"))) {
            throw new IllegalStateException("Invalid mock revocation ledger configuration");
        }
        FileChannel opened = null;
        try {
            Path file = Path.of(configured);
            if (!file.isAbsolute() || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
                    || !Files.getPosixFilePermissions(file, LinkOption.NOFOLLOW_LINKS).equals(PosixFilePermissions.fromString("rw-------"))) {
                throw new IOException();
            }
            opened = FileChannel.open(file, StandardOpenOption.READ, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
            if (opened.tryLock() == null) throw new IOException();
            long size = opened.size();
            if (size < HEADER.length() || size > CAP) throw new IOException();
            var buffer = ByteBuffer.allocate((int) size);
            while (buffer.hasRemaining()) if (opened.read(buffer) < 0) throw new IOException();
            byte[] data = buffer.array();
            if (!expected.isEmpty() && !MessageDigest.isEqual(digest(data).getBytes(StandardCharsets.US_ASCII),
                    expected.getBytes(StandardCharsets.US_ASCII))) throw new IOException();
            load(data);
            channel = opened; // Один активный writer на ledger; close освобождает эксклюзивный lock.
        } catch (IOException | RuntimeException failure) {
            if (opened != null) {
                try { opened.close(); } catch (IOException ignored) { }
            }
            throw new IllegalStateException("Mock revocation ledger could not be verified and opened");
        }
    }

    private void load(byte[] data) throws IOException {
        String content = new String(data, StandardCharsets.UTF_8);
        if (!content.startsWith(HEADER) || !content.endsWith("\n")) throw new IOException();
        var seen = new HashSet<UUID>();
        try (var lines = content.substring(HEADER.length()).lines()) {
            for (String line : (Iterable<String>) lines::iterator) {
                if (line.length() > ENTRY_LIMIT) throw new IOException();
                Entry entry = json.readValue(line, Entry.class);
                if (entry == null || entry.id() == null || entry.profileId() == null || entry.subjectId() == null
                        || entry.kind() == null || entry.occurredAt() == null || !seen.add(entry.id())
                        || ((entry.kind() == Kind.REVOKE) != (entry.consentId() != null))) throw new IOException();
                index(entry);
            }
        }
    }

    @Override public boolean enabled() { return channel != null; }

    @Override public synchronized Optional<Entry> append(UUID profile, UUID subject, UUID consent, Kind kind, Instant now) {
        if (!enabled()) return Optional.empty();
        // Обычное исключение откатывает SQL; BiometricException специально исключено из rollback.
        if (!ready) throw new IllegalStateException("Mock revocation ledger is not ready");
        var entry = new Entry(UUID.randomUUID(), profile, subject, consent, kind, now);
        try {
            byte[] bytes = json.writeValueAsBytes(entry);
            if (bytes.length > ENTRY_LIMIT || channel.size() + bytes.length + 1 > CAP) throw new IOException();
            // Уже удерживаем блокировку профиля. При сбое запись консервативно остаётся закрывающей в памяти.
            index(entry);
            channel.position(channel.size());
            var line = ByteBuffer.allocate(bytes.length + 1).put(bytes).put((byte) '\n').flip();
            while (line.hasRemaining()) channel.write(line);
            channel.force(true);
            return Optional.of(entry);
        } catch (IOException | RuntimeException failure) {
            ioFailed = true;
            closeGate();
            // SQL-транзакция откатится. Пока оператор не проверит журнал, запуск и операции закрыты.
            throw new IllegalStateException("Mock revocation ledger write failed");
        }
    }

    private void index(Entry entry) { entries.computeIfAbsent(entry.profileId(), key -> new ArrayList<>()).add(entry); }
    @Override public synchronized List<Entry> entries(UUID profile) { return List.copyOf(entries.getOrDefault(profile, List.of())); }
    @Override public synchronized Set<UUID> profiles() { return Set.copyOf(entries.keySet()); }
    @Override public void requireReady() { if (!ready) throw new BiometricException(DEPENDENCY_UNAVAILABLE); }
    @Override public synchronized void closeGate() { ready = false; }
    @Override public synchronized void openGate() { if (!ioFailed) ready = true; }

    @PreDestroy synchronized void close() {
        closeGate();
        if (channel != null) {
            try { channel.close(); } catch (IOException ignored) { }
        }
    }

    private static String digest(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("SHA-256 is required");
        }
    }
}
