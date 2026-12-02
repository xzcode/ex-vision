package io.exvision.recording;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.exvision.camera.Camera;
import io.exvision.alarm.AlarmActions;
import io.exvision.camera.CameraService;
import io.exvision.common.ApiException;
import io.exvision.media.MediaService;
import io.exvision.storage.StorageService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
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
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

@Service
public class RecordingService {
    public record Segment(String id, String cameraId, String poolId, String relativePath, Instant start, Instant end, double duration, long bytes) {
        public Map<String, Object> view() { return Map.of("id", id, "cameraId", cameraId, "start", start, "end", end, "duration", duration, "bytes", bytes, "playbackUrl", "/api/recordings/" + id + "/file"); }
    }
    private record Sample(long size, long observedAt) {}
    private final JdbcTemplate db;
    private final StorageService storage;
    private final CameraService cameras;
    private final MediaService media;
    private final ObjectMapper json;
    private final AlarmActions actions;
    private final String ffprobe;
    private final Map<Path, Sample> samples = new HashMap<>();
    private final Map<Path, Long> retryAfter = new HashMap<>();
    private final Object maintenanceLock = new Object();
    private final Map<String, Integer> leases = new HashMap<>();
    private volatile String warning = "";
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss-SSSSSS");

    public RecordingService(JdbcTemplate db, StorageService storage, CameraService cameras, MediaService media,
                            ObjectMapper json, @Value("${VISION_FFPROBE:ffprobe}") String ffprobe, AlarmActions actions) {
        this.db = db; this.storage = storage; this.cameras = cameras; this.media = media; this.json = json; this.ffprobe = ffprobe; this.actions=actions;
        db.execute("CREATE TABLE IF NOT EXISTS vision_segment (id VARCHAR(36) PRIMARY KEY, camera_id VARCHAR(36) NOT NULL, pool_id VARCHAR(80) NOT NULL, relative_path VARCHAR(1024) NOT NULL, start_ms BIGINT NOT NULL, end_ms BIGINT NOT NULL, duration DOUBLE PRECISION NOT NULL, file_bytes BIGINT NOT NULL, UNIQUE(pool_id,relative_path))");
        db.execute("ALTER TABLE vision_segment ADD COLUMN IF NOT EXISTS buffer_only BOOLEAN NOT NULL DEFAULT FALSE");
        db.execute("CREATE INDEX IF NOT EXISTS vision_segment_camera_time ON vision_segment(camera_id,start_ms,end_ms)");
        db.execute("CREATE TABLE IF NOT EXISTS vision_archive_policy (camera_id VARCHAR(36) PRIMARY KEY, retention_days INTEGER NOT NULL)");
    }
    public String warning() { return warning; }
    public static Instant startOf(String filename) {
        if (!filename.endsWith(".mp4")) throw new IllegalArgumentException("Not a recording segment");
        return LocalDateTime.parse(filename.substring(0, filename.length() - 4), STAMP).toInstant(ZoneOffset.UTC);
    }
    static String cameraIdFromDirectory(String directory) {
        if (directory.matches("(?:cam_|buf_(?:cam_)?)[a-f0-9]{32}")) {
            String raw = directory.substring(directory.length() - 32);
            return raw.substring(0, 8) + "-" + raw.substring(8, 12) + "-" + raw.substring(12, 16) + "-" + raw.substring(16, 20) + "-" + raw.substring(20);
        }
        return UUID.fromString(directory).toString();
    }
    @Scheduled(fixedDelayString = "${VISION_INDEX_MS:4000}", initialDelay = 2000)
    public void scan() {
        synchronized (maintenanceLock) { scanInternal(); }
    }
    private void scanInternal() {
        List<String> problems = new ArrayList<>(); Set<Path> observed = new HashSet<>();
        int probes = 0;
        try {
            for (Camera camera : cameras.list()) {
                if (db.update("UPDATE vision_archive_policy SET retention_days=? WHERE camera_id=?", camera.retentionDays(), camera.id()) == 0)
                    db.update("INSERT INTO vision_archive_policy (camera_id,retention_days) VALUES (?,?)", camera.id(), camera.retentionDays());
            }
            for (StorageService.Pool pool : storage.pools()) {
                if (!storage.writable(pool)) { problems.add("Recording storage is unavailable: " + pool.name()); continue; }
                try (Stream<Path> directories = Files.list(pool.path())) {
                    for (Path cameraDir : directories.filter(p -> Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS)).toList()) {
                        String cameraId;
                        try { cameraId = cameraIdFromDirectory(cameraDir.getFileName().toString()); } catch (IllegalArgumentException e) { continue; }
                        List<Path> files;
                        try (Stream<Path> listing = Files.list(cameraDir)) {
                            files = listing.filter(p -> Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS) && p.getFileName().toString().endsWith(".mp4")).sorted().toList();
                        }
                        for (int i = 0; i < files.size(); i++) {
                            Path file = files.get(i); observed.add(file);
                            String relative = pool.path().relativize(file).toString();
                            Long exists = db.queryForObject("SELECT COUNT(*) FROM vision_segment WHERE pool_id=? AND relative_path=?", Long.class, pool.id(), relative);
                            if (exists != null && exists > 0) continue;
                            long size = Files.size(file), now = System.currentTimeMillis();
                            Sample old = samples.get(file);
                            if (old == null || old.size != size) { samples.put(file, new Sample(size, now)); continue; }
                            if (size < 16 || now - old.observedAt < 2500) continue;
                            boolean newest = i == files.size() - 1;
                            if (newest && (!media.online() || media.isRecordingDirectory(cameraId, pool, cameraDir.getFileName().toString()))) continue;
                            if (probes >= 128 || retryAfter.getOrDefault(file, 0L) > now) continue;
                            try {
                                Instant start = startOf(file.getFileName().toString());
                                probes++;
                                double duration = duration(storage.trustedFile(pool.id(), relative));
                                if (!Double.isFinite(duration) || duration <= 0) continue;
                                long end = start.toEpochMilli() + Math.round(duration * 1000);
                                db.update("INSERT INTO vision_segment (id,camera_id,pool_id,relative_path,start_ms,end_ms,duration,file_bytes,buffer_only) VALUES (?,?,?,?,?,?,?,?,?)",
                                    UUID.randomUUID().toString(), cameraId, pool.id(), relative, start.toEpochMilli(), end, duration, size, cameraDir.getFileName().toString().startsWith("buf_"));
                                samples.remove(file);
                                retryAfter.remove(file);
                            } catch (Exception e) { retryAfter.put(file, now + 60000); problems.add("A segment could not be indexed; verify FFprobe and recording integrity"); }
                        }
                    }
                } catch (IOException e) { problems.add("Cannot scan recording pool: " + pool.name()); }
            }
            samples.keySet().retainAll(observed);
            retryAfter.keySet().retainAll(observed);
            pruneMissing();
            discardExpiredBuffers();
            if (storage.retentionEnabled()) retain();
        } catch (Exception e) { problems.add("Recording maintenance failed; check database and storage availability"); }
        warning = String.join("; ", problems.stream().distinct().toList());
    }
    double duration(Path file) throws Exception {
        ProcessRunner.Result result = ProcessRunner.run(List.of(ffprobe, "-v", "error", "-show_entries", "format=duration", "-of", "json", file.toString()), Duration.ofSeconds(20));
        if (result.exitCode() != 0) throw new IOException("FFprobe could not inspect a segment");
        return json.readTree(result.output()).path("format").path("duration").asDouble(0);
    }
    private void pruneMissing() {
        for (Segment segment : all()) {
            StorageService.Pool pool = storage.pools().stream().filter(p -> p.id().equals(segment.poolId())).findFirst().orElse(null);
            if (pool == null || !storage.writable(pool)) continue; // A temporarily missing mount is not a deletion.
            Path candidate = pool.path().resolve(segment.relativePath()).normalize();
            if (candidate.startsWith(pool.path()) && !Files.exists(candidate, LinkOption.NOFOLLOW_LINKS)) {
                synchronized (this) { if (!leased(segment.id())) db.update("DELETE FROM vision_segment WHERE id=?", segment.id()); }
            }
        }
    }
    /** Only the dedicated event buffer is eligible; ordinary archives never inherit a new buffer policy. */
    private void discardExpiredBuffers() {
        long now=System.currentTimeMillis(); Map<String,Integer> pre=actions.preBuffers();
        for(Segment segment:db.query("SELECT * FROM vision_segment WHERE buffer_only=TRUE ORDER BY start_ms",this::map)) {
            // Covers segment finalization/indexing jitter and prevents a concurrent new alarm from losing pre-roll.
            long cutoff=now-(pre.getOrDefault(segment.cameraId(),0)+20L)*1000;
            if(segment.end().toEpochMilli()<cutoff && !actions.protectedBuffer(segment.cameraId(),segment.start().toEpochMilli(),segment.end().toEpochMilli(),now))removeSegment(segment);
        }
    }
    private void retain() {
        Map<String, Integer> retention = new HashMap<>();
        db.query("SELECT camera_id,retention_days FROM vision_archive_policy", rs -> { retention.put(rs.getString(1), rs.getInt(2)); });
        List<Segment> chronological = all(); long now = System.currentTimeMillis();
        for (Segment segment : chronological) {
            int days = retention.getOrDefault(segment.cameraId(), 30);
            if (segment.end().toEpochMilli() < now - Duration.ofDays(days).toMillis()) removeSegment(segment);
        }
        for (StorageService.Pool pool : storage.pools()) {
            if (!storage.writable(pool)) continue;
            for (Segment segment : chronological) {
                if (!storage.underPressure(pool)) break;
                if (segment.poolId().equals(pool.id())) removeSegment(segment);
            }
        }
    }
    private synchronized void removeSegment(Segment segment) {
        if (leased(segment.id())) return;
        try {
            Path path = storage.trustedFile(segment.poolId(), segment.relativePath());
            // Scanner never indexes the actively written tail; only finalized, trusted segments reach this code.
            Files.delete(path); db.update("DELETE FROM vision_segment WHERE id=?", segment.id());
        } catch (IOException ignored) {}
    }
    public synchronized void lease(List<Segment> segments) { for (Segment s : segments) leases.merge(s.id(), 1, Integer::sum); }
    public synchronized void release(List<Segment> segments) { for (Segment s : segments) leases.computeIfPresent(s.id(), (id, n) -> n <= 1 ? null : n - 1); }
    private boolean leased(String id) { return leases.containsKey(id); }
    public Map<String, Object> query(String cameraId, Instant start, Instant end) {
        validateRange(start, end); UUID.fromString(cameraId);
        List<Segment> segments = between(cameraId, start, end);
        double total = segments.stream().mapToDouble(s -> Math.max(0, Math.min(end.toEpochMilli(), s.end.toEpochMilli()) - Math.max(start.toEpochMilli(), s.start.toEpochMilli())) / 1000.0).sum();
        return Map.of("segments", segments.stream().map(Segment::view).toList(), "totalDuration", total, "source", "index");
    }
    public void validateRange(Instant start, Instant end) {
        if (start == null || end == null || !end.isAfter(start)) throw ApiException.badRequest("End must be after start");
        if (Duration.between(start, end).compareTo(Duration.ofDays(31)) > 0) throw ApiException.badRequest("Query up to 31 days at a time");
    }
    public List<Segment> between(String cameraId, Instant start, Instant end) {
        return db.query("SELECT * FROM vision_segment WHERE camera_id=? AND end_ms>? AND start_ms<? ORDER BY start_ms", this::map, cameraId, start.toEpochMilli(), end.toEpochMilli());
    }
    public Segment get(String id) {
        return db.query("SELECT * FROM vision_segment WHERE id=?", this::map, id).stream().findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Recording not found"));
    }
    public Path file(Segment segment) {
        try { return storage.trustedFile(segment.poolId(), segment.relativePath()); }
        catch (IOException e) { throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Recording file is unavailable"); }
    }
    private List<Segment> all() { return db.query("SELECT * FROM vision_segment ORDER BY start_ms", this::map); }
    private Segment map(ResultSet rs, int row) throws SQLException {
        return new Segment(rs.getString("id"), rs.getString("camera_id"), rs.getString("pool_id"), rs.getString("relative_path"),
            Instant.ofEpochMilli(rs.getLong("start_ms")), Instant.ofEpochMilli(rs.getLong("end_ms")), rs.getDouble("duration"), rs.getLong("file_bytes"));
    }
}
