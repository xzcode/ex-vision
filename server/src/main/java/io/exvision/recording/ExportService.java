package io.exvision.recording;

import jakarta.annotation.PreDestroy;
import io.exvision.common.ApiException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

@Service
public class ExportService {
    public record Job(String id, String cameraId, Instant start, Instant end, String status, Instant createdAt, String message, long bytes) {
        public Map<String, Object> view() { return Map.of("id", id, "cameraId", cameraId, "start", start, "end", end, "status", status, "createdAt", createdAt,
            "progress", "COMPLETED".equals(status) ? 100 : 0, "message", message, "bytes", bytes, "downloadUrl", "COMPLETED".equals(status) ? "/api/exports/" + id + "/file" : ""); }
    }
    private final JdbcTemplate db;
    private final RecordingService recordings;
    private final Path root;
    private final String ffmpeg;
    private final long maximumSeconds;
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new ArrayBlockingQueue<>(16), Thread.ofPlatform().name("vision-export-").daemon(true).factory());
    public ExportService(JdbcTemplate db, RecordingService recordings,
                         @Value("${VISION_EXPORT_DIR:${VISION_DATA_DIR:./data}/exports}") String directory,
                         @Value("${VISION_FFMPEG:ffmpeg}") String ffmpeg,
                         @Value("${VISION_MAX_EXPORT_SECONDS:86400}") long maximumSeconds) throws IOException {
        this.db = db; this.recordings = recordings; this.ffmpeg = ffmpeg; this.maximumSeconds = maximumSeconds;
        Files.createDirectories(Path.of(directory)); root = Path.of(directory).toRealPath();
        db.execute("CREATE TABLE IF NOT EXISTS vision_export (id VARCHAR(36) PRIMARY KEY, camera_id VARCHAR(36) NOT NULL, start_ms BIGINT NOT NULL, end_ms BIGINT NOT NULL, job_status VARCHAR(20) NOT NULL, created_ms BIGINT NOT NULL, message VARCHAR(1024) NOT NULL, file_bytes BIGINT NOT NULL DEFAULT 0)");
        db.update("UPDATE vision_export SET job_status='FAILED',message='Server restarted before this export finished; submit it again' WHERE job_status IN ('QUEUED','RUNNING')");
        try (var files = Files.list(root)) { for (Path file : files.filter(p -> p.getFileName().toString().matches("[a-f0-9-]{36}\\.(partial\\.mp4|concat|log)")).toList()) Files.deleteIfExists(file); }
    }
    public Job create(String cameraId, Instant start, Instant end) {
        recordings.validateRange(start, end); UUID.fromString(cameraId);
        if (Duration.between(start, end).getSeconds() > maximumSeconds) throw ApiException.badRequest("Export duration exceeds this server's configured maximum");
        List<RecordingService.Segment> segments;
        synchronized (recordings) {
            segments = recordings.between(cameraId, start, end);
            validateCoverage(segments, start, end);
            recordings.lease(segments);
        }
        String id = UUID.randomUUID().toString();
        try {
            long required = segments.stream().mapToLong(RecordingService.Segment::bytes).sum();
            long free = Files.getFileStore(root).getUsableSpace();
            if (free < required + 256L * 1024 * 1024) throw new ResponseStatusException(HttpStatus.INSUFFICIENT_STORAGE, "Insufficient export disk space");
            db.update("INSERT INTO vision_export (id,camera_id,start_ms,end_ms,job_status,created_ms,message,file_bytes) VALUES (?,?,?,?,?,?,?,?)",
                id, cameraId, start.toEpochMilli(), end.toEpochMilli(), "QUEUED", System.currentTimeMillis(), "Stream-copy export; cuts follow available keyframes", 0L);
            worker.execute(() -> run(id, segments, start, end));
            return get(id);
        } catch (RejectedExecutionException e) {
            recordings.release(segments); db.update("DELETE FROM vision_export WHERE id=?", id);
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Export queue is busy; retry after an existing export finishes");
        } catch (IOException e) {
            recordings.release(segments); throw new ResponseStatusException(HttpStatus.INSUFFICIENT_STORAGE, "Export storage is unavailable");
        } catch (RuntimeException e) { recordings.release(segments); throw e; }
    }
    public static void validateCoverage(List<RecordingService.Segment> segments, Instant start, Instant end) {
        if (segments.isEmpty()) throw ApiException.badRequest("No finalized recordings cover this range yet");
        long cursor = start.toEpochMilli();
        for (RecordingService.Segment segment : segments) {
            if (segment.start().toEpochMilli() - cursor > 1500) throw ApiException.badRequest("The selected range contains a recording gap; choose a continuous interval");
            cursor = Math.max(cursor, segment.end().toEpochMilli());
        }
        if (cursor + 500 < end.toEpochMilli()) throw ApiException.badRequest("The end of this range has not been recorded or indexed yet");
    }
    private void run(String id, List<RecordingService.Segment> segments, Instant start, Instant end) {
        Path concat = root.resolve(id + ".concat"), partial = root.resolve(id + ".partial.mp4"), complete = root.resolve(id + ".mp4");
        try {
            db.update("UPDATE vision_export SET job_status='RUNNING' WHERE id=?", id);
            StringBuilder manifest = new StringBuilder("ffconcat version 1.0\n");
            for (RecordingService.Segment segment : segments) {
                String file = recordings.file(segment).toString().replace("'", "'\\''");
                manifest.append("file '").append(file).append("'\n");
                manifest.append("duration ").append(String.format(Locale.ROOT, "%.6f", segment.duration())).append('\n');
            }
            Files.writeString(concat, manifest);
            double offset = Math.max(0, (start.toEpochMilli() - segments.getFirst().start().toEpochMilli()) / 1000.0);
            double duration = Duration.between(start, end).toMillis() / 1000.0;
            List<String> command = new ArrayList<>(List.of(ffmpeg, "-hide_banner", "-loglevel", "error", "-nostdin", "-y", "-f", "concat", "-safe", "0",
                "-ss", String.format(Locale.ROOT, "%.3f", offset), "-i", concat.toString(), "-t", String.format(Locale.ROOT, "%.3f", duration),
                "-map", "0:v:0", "-map", "0:a?", "-c", "copy", "-avoid_negative_ts", "make_zero", "-movflags", "+faststart", partial.toString()));
            ProcessRunner.Result result = ProcessRunner.run(command, Duration.ofMinutes(30));
            if (result.exitCode() != 0 || !Files.isRegularFile(partial) || Files.size(partial) < 32)
                throw new IOException("FFmpeg could not export these segments; verify codec compatibility and recording integrity");
            if (recordings.duration(partial) <= 0) throw new IOException("Export contains no playable duration");
            Files.move(partial, complete, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            db.update("UPDATE vision_export SET job_status='COMPLETED',file_bytes=?,message=? WHERE id=?", Files.size(complete), "Ready. Stream-copy cuts are keyframe-aligned; audio/video codecs are preserved.", id);
        } catch (Exception e) {
            db.update("UPDATE vision_export SET job_status='FAILED',message=? WHERE id=?", "Export failed; check FFmpeg, available space and recording codec continuity", id);
        } finally {
            recordings.release(segments);
            try { Files.deleteIfExists(concat); Files.deleteIfExists(partial); } catch (IOException ignored) {}
        }
    }
    public List<Map<String, Object>> list() { return db.query("SELECT * FROM vision_export ORDER BY created_ms DESC", this::map).stream().map(Job::view).toList(); }
    public Job get(String id) { return db.query("SELECT * FROM vision_export WHERE id=?", this::map, id).stream().findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Export not found")); }
    public Path file(String id) {
        Job job = get(id);
        if (!"COMPLETED".equals(job.status)) throw new ResponseStatusException(HttpStatus.CONFLICT, "Export is not complete");
        Path file = root.resolve(UUID.fromString(id) + ".mp4");
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Export file is unavailable");
        return file;
    }
    public void delete(String id) {
        Job job = get(id);
        if (List.of("QUEUED", "RUNNING").contains(job.status)) throw new ResponseStatusException(HttpStatus.CONFLICT, "Wait for the export to finish before deleting it");
        try { Files.deleteIfExists(root.resolve(UUID.fromString(id) + ".mp4")); }
        catch (IOException e) { throw new ResponseStatusException(HttpStatus.CONFLICT, "Cannot remove export file"); }
        db.update("DELETE FROM vision_export WHERE id=?", id);
    }
    private Job map(ResultSet rs, int n) throws SQLException {
        return new Job(rs.getString("id"), rs.getString("camera_id"), Instant.ofEpochMilli(rs.getLong("start_ms")), Instant.ofEpochMilli(rs.getLong("end_ms")),
            rs.getString("job_status"), Instant.ofEpochMilli(rs.getLong("created_ms")), rs.getString("message"), rs.getLong("file_bytes"));
    }
    @PreDestroy void stop() { worker.shutdownNow(); }
}
