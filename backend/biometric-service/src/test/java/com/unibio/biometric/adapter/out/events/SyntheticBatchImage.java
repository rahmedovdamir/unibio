package com.unibio.biometric.adapter.out.events;

import com.unibio.biometric.application.port.TestEnrollmentImagePort;
import org.springframework.stereotype.Component;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

@Component
class SyntheticBatchImage implements TestEnrollmentImagePort {
    private final byte[] fixture = create();

    @Override public byte[] fixture() { return fixture.clone(); }

    private static byte[] create() {
        try {
            // Фиксированный геометрический тестовый образец, не фотография и не пользовательский upload.
            byte[] seed = MessageDigest.getInstance("SHA-256")
                    .digest("synthetic-fixture-v1:0:0".getBytes(StandardCharsets.UTF_8));
            var image = new BufferedImage(64, 64, BufferedImage.TYPE_INT_RGB);
            for (int y = 0; y < 64; y++) {
                for (int x = 0; x < 64; x++) {
                    int offset = ((y / 8) * 8 + x / 8) * 3;
                    int rgb = (seed[offset % 32] & 255) << 16 | (seed[(offset + 1) % 32] & 255) << 8
                            | (seed[(offset + 2) % 32] & 255);
                    image.setRGB(x, y, rgb);
                }
            }
            var output = new ByteArrayOutputStream();
            if (!ImageIO.write(image, "png", output)) throw new IllegalStateException("PNG encoder missing");
            return output.toByteArray();
        } catch (IOException | NoSuchAlgorithmException error) {
            throw new IllegalStateException("Synthetic fixture unavailable");
        }
    }
}
