package io.exvision.media;

import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;

@Service
public class MediaTokenService {
    private final byte[] key;
    public MediaTokenService(MediaSettings settings) { key = settings.secret.getBytes(StandardCharsets.UTF_8); }
    public record Ticket(String token, Instant expiresAt) {}
    public Ticket issue(String path) {
        Instant expiry = Instant.now().plusSeconds(600);
        String payload = encode((path + ":" + expiry.getEpochSecond()).getBytes(StandardCharsets.UTF_8));
        return new Ticket(payload + "." + encode(sign(payload)), expiry);
    }
    public Instant validate(String token, String path) {
        try {
            if (token == null || token.length() > 1024 || !path.matches("cam_[a-f0-9]{32}(_sub)?")) return null;
            String[] parts = token.split("\\.", -1);
            if (parts.length != 2 || !MessageDigest.isEqual(sign(parts[0]), Base64.getUrlDecoder().decode(parts[1]))) return null;
            String[] data = new String(Base64.getUrlDecoder().decode(parts[0]), StandardCharsets.UTF_8).split(":", -1);
            if (data.length != 2 || !data[0].equals(path)) return null;
            Instant expires = Instant.ofEpochSecond(Long.parseLong(data[1]));
            return expires.isAfter(Instant.now()) && expires.isBefore(Instant.now().plusSeconds(601)) ? expires : null;
        } catch (RuntimeException e) { return null; }
    }
    private String encode(byte[] value) { return Base64.getUrlEncoder().withoutPadding().encodeToString(value); }
    private byte[] sign(String payload) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256"); mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(payload.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) { throw new IllegalStateException("Cannot sign media ticket", e); }
    }
}
