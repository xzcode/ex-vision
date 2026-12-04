package io.exvision.media;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MediaPolicyTest {
    @TempDir Path temp;
    @Test void overnightScheduleUsesStartingWeekdayAndLocalTimezone() {
        // Monday night in Kuala Lumpur continues into Tuesday morning.
        assertThat(RecordingSchedule.active("SCHEDULED", List.of(1), "22:00", "06:00", "Asia/Kuala_Lumpur", Instant.parse("2026-11-30T15:00:00Z"))).isTrue();
        assertThat(RecordingSchedule.active("SCHEDULED", List.of(1), "22:00", "06:00", "Asia/Kuala_Lumpur", Instant.parse("2026-11-30T21:59:59Z"))).isTrue();
        assertThat(RecordingSchedule.active("SCHEDULED", List.of(1), "22:00", "06:00", "Asia/Kuala_Lumpur", Instant.parse("2026-11-30T22:00:00Z"))).isFalse();
        assertThat(RecordingSchedule.active("SCHEDULED", List.of(1), "22:00", "06:00", "Asia/Kuala_Lumpur", Instant.parse("2026-12-01T15:00:00Z"))).isFalse();
        assertThat(RecordingSchedule.active("OFF", List.of(1), "00:00", "00:00", "UTC", Instant.now())).isFalse();
    }
    @Test void ticketsAreBoundToOnePathAndTamperingIsDenied() throws Exception {
        MediaSettings config = new MediaSettings("http://127.0.0.1:9997", "a-long-unique-test-secret-for-media", temp.toString(), "/media/hls", "/media/webrtc", 60, false, false);
        MediaTokenService tokens = new MediaTokenService(config);
        String path = "cam_0123456789abcdef0123456789abcdef";
        var ticket = tokens.issue(path);
        assertThat(tokens.validate(ticket.token(), path)).isEqualTo(ticket.expiresAt().truncatedTo(java.time.temporal.ChronoUnit.SECONDS));
        assertThat(tokens.validate(ticket.token(), path + "_sub")).isNull();
        assertThat(tokens.validate("x" + ticket.token(), path)).isNull();
        assertThat(tokens.validate(ticket.token(), "../../anything")).isNull();
        assertThat(tokens.validate(null, path)).isNull();
    }
    @Test void truncatedCredentialFileFailsClosed() throws Exception {
        java.nio.file.Files.writeString(temp.resolve("media-secret"), "");
        assertThatThrownBy(() -> new MediaSettings("http://127.0.0.1:9997", "", temp.toString(), "/media/hls", "/media/webrtc", 60, false, false))
            .isInstanceOf(IllegalStateException.class).hasMessageContaining("credential is invalid");
    }
}
