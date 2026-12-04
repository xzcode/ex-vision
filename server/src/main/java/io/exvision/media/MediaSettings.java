package io.exvision.media;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.util.Base64;

@Component
public class MediaSettings {
    public final String apiUrl;
    public final String secret;
    public final String publicHls;
    public final String publicWebrtc;
    public final int segmentSeconds;
    public final boolean allowTestPublish;
    public final boolean serverRecordingEnabled;

    public MediaSettings(@Value("${VISION_MEDIA_API:http://127.0.0.1:9997}") String apiUrl,
                         @Value("${VISION_MEDIA_SECRET:}") String secret,
                         @Value("${VISION_DATA_DIR:./data}") String dataDir,
                         @Value("${VISION_PUBLIC_HLS:/media/hls}") String publicHls,
                         @Value("${VISION_PUBLIC_WEBRTC:/media/webrtc}") String publicWebrtc,
                         @Value("${VISION_SEGMENT_SECONDS:60}") int segmentSeconds,
                         @Value("${VISION_ALLOW_TEST_PUBLISH:false}") boolean allowTestPublish,
                         @Value("${VISION_SERVER_RECORDING_ENABLED:false}") boolean serverRecordingEnabled) throws IOException {
        this.apiUrl = apiUrl.replaceAll("/+$", "");
        this.publicHls = publicHls.replaceAll("/+$", "");
        this.publicWebrtc = publicWebrtc.replaceAll("/+$", "");
        if (segmentSeconds < 2 || segmentSeconds > 3600) throw new IllegalArgumentException("Segment duration must be 2–3600 seconds");
        this.segmentSeconds = segmentSeconds;
        this.allowTestPublish = allowTestPublish;
        this.serverRecordingEnabled = serverRecordingEnabled;
        if (!secret.isBlank()) {
            if (secret.length() < 24) throw new IllegalArgumentException("VISION_MEDIA_SECRET must contain at least 24 characters");
            this.secret = secret;
        } else {
            Path file = Path.of(dataDir).toAbsolutePath().resolve("media-secret");
            Files.createDirectories(file.getParent());
            if (!Files.exists(file)) {
                byte[] bytes = new byte[32]; new SecureRandom().nextBytes(bytes);
                Path pending;
                try {
                    pending = Files.createTempFile(file.getParent(), ".media-secret-", ".tmp", PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
                } catch (UnsupportedOperationException e) { pending = Files.createTempFile(file.getParent(), ".media-secret-", ".tmp"); }
                try {
                    Files.writeString(pending, Base64.getUrlEncoder().withoutPadding().encodeToString(bytes));
                    try { Files.move(pending, file, java.nio.file.StandardCopyOption.ATOMIC_MOVE); }
                    catch (java.nio.file.AtomicMoveNotSupportedException e) { Files.move(pending, file); }
                } finally { Files.deleteIfExists(pending); }
            }
            this.secret = Files.readString(file).trim();
            if (this.secret.length() < 24) throw new IllegalStateException("Saved media service credential is invalid; restore it from backup or configure VISION_MEDIA_SECRET");
        }
    }
}
