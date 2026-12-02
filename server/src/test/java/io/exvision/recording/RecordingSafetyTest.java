package io.exvision.recording;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.exvision.camera.CameraService;
import io.exvision.media.MediaService;
import io.exvision.storage.StorageService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class RecordingSafetyTest {
    @TempDir Path temp;
    JdbcTemplate database() { return new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:r" + UUID.randomUUID() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1", "sa", "")); }
    @Test void retentionPreservesExportLeasesAndOnlyRemovesKnownFiles() throws Exception {
        JdbcTemplate db = database(); ObjectMapper json = new ObjectMapper();
        StorageService storage = new StorageService(db, json, temp.resolve("recordings").toString(), "");
        CameraService cameras = mock(CameraService.class); when(cameras.list()).thenReturn(List.of());
        MediaService media = mock(MediaService.class); when(media.online()).thenReturn(true);
        RecordingService recordings = new RecordingService(db, storage, cameras, media, json, "ffprobe", mock(io.exvision.alarm.AlarmActions.class));
        String camera = UUID.randomUUID().toString(), id = UUID.randomUUID().toString();
        Path dir = Files.createDirectory(temp.resolve("recordings").resolve(camera));
        Path file = dir.resolve("2020-01-01_00-00-00-000000.mp4"); Files.write(file, new byte[64]);
        Path unrelated = dir.resolve("operator-notes.txt"); Files.writeString(unrelated, "keep");
        long start = Instant.parse("2020-01-01T00:00:00Z").toEpochMilli();
        db.update("INSERT INTO vision_segment(id,camera_id,pool_id,relative_path,start_ms,end_ms,duration,file_bytes) VALUES (?,?,?,?,?,?,?,?)", id, camera, "default", camera + "/" + file.getFileName(), start, start + 60000, 60.0, 64);
        var segments = List.of(recordings.get(id)); recordings.lease(segments); recordings.scan();
        assertThat(file).exists();
        recordings.release(segments); recordings.scan();
        assertThat(file).doesNotExist(); assertThat(unrelated).exists();
        assertThat(db.queryForObject("SELECT COUNT(*) FROM vision_segment", Integer.class)).isZero();
    }
    @Test void traversalAndSymlinkCannotLeaveConfiguredStorage() throws Exception {
        StorageService storage = new StorageService(database(), new ObjectMapper(), temp.resolve("recordings").toString(), "");
        Path outside = temp.resolve("private.txt"); Files.writeString(outside, "private");
        assertThatThrownBy(() -> storage.trustedFile("default", "../private.txt")).isInstanceOf(java.io.IOException.class);
        try {
            Files.createSymbolicLink(temp.resolve("recordings/link.mp4"), outside);
            assertThatThrownBy(() -> storage.trustedFile("default", "link.mp4")).isInstanceOf(java.io.IOException.class);
        } catch (UnsupportedOperationException ignored) { /* Windows runners may not grant symlink permission. */ }
    }
    @Test void exportsRejectMissingFootageInsteadOfSilentlyCompressingTime() {
        Instant start = Instant.parse("2026-12-01T12:00:00Z");
        var a = new RecordingService.Segment("a", "camera", "default", "a.mp4", start, start.plusSeconds(10), 10, 100);
        var b = new RecordingService.Segment("b", "camera", "default", "b.mp4", start.plusSeconds(20), start.plusSeconds(30), 10, 100);
        assertThatThrownBy(() -> ExportService.validateCoverage(List.of(a, b), start, start.plusSeconds(30))).hasMessageContaining("gap");
        assertThatCode(() -> ExportService.validateCoverage(List.of(a), start.plusSeconds(2), start.plusSeconds(8))).doesNotThrowAnyException();
        assertThat(RecordingService.startOf("2026-12-01_12-34-56-123456.mp4")).isEqualTo(Instant.parse("2026-12-01T12:34:56.123456Z"));
        assertThat(RecordingService.cameraIdFromDirectory("cam_0123456789abcdef0123456789abcdef")).isEqualTo("01234567-89ab-cdef-0123-456789abcdef");
    }
}
