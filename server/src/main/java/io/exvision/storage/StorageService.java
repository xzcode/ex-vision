package io.exvision.storage;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.exvision.common.ApiException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.FileStore;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class StorageService {
    public record Pool(String id, String name, Path path) {}
    private final JdbcTemplate db;
    private final List<Pool> pools;
    private final Map<String, PoolIdentity> identities = new ConcurrentHashMap<>();
    private final Map<String, String> unavailable = new ConcurrentHashMap<>();
    private final Object identityLock = new Object();
    private record PoolIdentity(String root, String marker, String fileStore) {}
    private volatile int reservePercent = 10;
    private volatile boolean retentionEnabled = true;

    public StorageService(JdbcTemplate db, ObjectMapper json,
                          @Value("${VISION_RECORDING_DIR:${VISION_DATA_DIR:./data}/recordings}") String directory,
                          @Value("${VISION_STORAGE_POOLS:}") String poolJson) throws IOException {
        this.db = db;
        db.execute("CREATE TABLE IF NOT EXISTS vision_storage_setting (setting_key VARCHAR(80) PRIMARY KEY, setting_value VARCHAR(256) NOT NULL)");
        db.execute("CREATE TABLE IF NOT EXISTS vision_camera_pool (camera_id VARCHAR(36) PRIMARY KEY, pool_id VARCHAR(80) NOT NULL)");
        db.execute("CREATE TABLE IF NOT EXISTS vision_pool_identity (pool_id VARCHAR(80) PRIMARY KEY, real_root VARCHAR(4096) NOT NULL, marker_token VARCHAR(128) NOT NULL, store_fingerprint VARCHAR(2048) NOT NULL)");
        List<Pool> configured = new ArrayList<>();
        if (poolJson.isBlank()) configured.add(new Pool("default", "Primary recordings", prepare(Path.of(directory), true)));
        else {
            JsonNode nodes = json.readTree(poolJson);
            if (!nodes.isArray() || nodes.isEmpty()) throw new IllegalArgumentException("VISION_STORAGE_POOLS must be a nonempty JSON array");
            Set<String> ids = new HashSet<>(); Set<Path> paths = new HashSet<>();
            for (JsonNode n : nodes) {
                String id = n.path("id").asText();
                if (!id.matches("[a-zA-Z0-9_-]{1,80}") || !ids.add(id)) throw new IllegalArgumentException("Storage pool IDs must be unique and filesystem-safe");
                String location = n.path("path").asText();
                if (location.isBlank()) throw new IllegalArgumentException("Every storage pool requires an explicit path");
                Path path = prepare(Path.of(location), false);
                if (paths.stream().anyMatch(p -> p.startsWith(path) || path.startsWith(p))) throw new IllegalArgumentException("Storage pools must not overlap");
                paths.add(path); configured.add(new Pool(id, n.path("name").asText(id), path));
            }
        }
        pools = List.copyOf(configured);
        for (Pool pool : pools) {
            List<PoolIdentity> saved = db.query("SELECT real_root,marker_token,store_fingerprint FROM vision_pool_identity WHERE pool_id=?",
                (rs, row) -> new PoolIdentity(rs.getString(1), rs.getString(2), rs.getString(3)), pool.id());
            if (!saved.isEmpty()) identities.put(pool.id(), saved.getFirst());
            writable(pool); // First use enrolls an existing mount. Existing identities are never silently replaced.
        }
        for (Map<String, Object> row : db.queryForList("SELECT setting_key, setting_value FROM vision_storage_setting")) {
            if ("reservePercent".equals(row.get("SETTING_KEY")) || "reservePercent".equals(row.get("setting_key"))) reservePercent = Integer.parseInt(String.valueOf(row.getOrDefault("SETTING_VALUE", row.get("setting_value"))));
            if ("retentionEnabled".equals(row.get("SETTING_KEY")) || "retentionEnabled".equals(row.get("setting_key"))) retentionEnabled = Boolean.parseBoolean(String.valueOf(row.getOrDefault("SETTING_VALUE", row.get("setting_value"))));
        }
    }
    private Path prepare(Path path, boolean create) {
        Path absolute = path.toAbsolutePath().normalize();
        try {
            if (create) Files.createDirectories(absolute);
            if (Files.isDirectory(absolute)) return absolute.toRealPath();
        } catch (IOException ignored) { /* Offline pools do not prevent the management server from starting. */ }
        return absolute;
    }
    public List<Pool> pools() { return pools; }
    public int reservePercent() { return reservePercent; }
    public boolean retentionEnabled() { return retentionEnabled; }
    public synchronized Pool poolFor(String cameraId) {
        List<String> assigned = db.query("SELECT pool_id FROM vision_camera_pool WHERE camera_id=?", (rs, n) -> rs.getString(1), cameraId);
        Pool current = assigned.isEmpty() ? null : pools.stream().filter(p -> p.id().equals(assigned.getFirst())).findFirst().orElse(null);
        if (current != null && writable(current) && !underPressure(current)) return current;
        Pool next = pools.stream().filter(this::writable).filter(p -> !underPressure(p)).max(Comparator.comparingLong(this::usable)).orElse(current != null ? current : pools.getFirst());
        if (current == null || !current.id().equals(next.id())) {
            if (db.update("UPDATE vision_camera_pool SET pool_id=? WHERE camera_id=?", next.id(), cameraId) == 0)
                db.update("INSERT INTO vision_camera_pool (camera_id,pool_id) VALUES (?,?)", cameraId, next.id());
        }
        return next;
    }
    /** Checks the enrolled volume marker as well as the filesystem identity: an empty mountpoint is not a healthy disk. */
    public boolean writable(Pool pool) {
        try {
            if (!Files.isDirectory(pool.path(), LinkOption.NOFOLLOW_LINKS) || !Files.isWritable(pool.path())) throw new IOException("directory unavailable or read-only");
            PoolIdentity identity = identities.get(pool.id());
            if (identity == null) {
                synchronized (identityLock) {
                    identity = identities.get(pool.id());
                    if (identity == null) identity = enroll(pool);
                }
            }
            if (!pool.path().toString().equals(identity.root())) throw new IOException("configured root differs from its enrolled volume");
            if (!fingerprint(pool.path()).equals(identity.fileStore())) throw new IOException("mounted filesystem has changed");
            if (!readMarker(markerPath(pool)).equals(identity.marker())) throw new IOException("volume marker is missing or does not match");
            unavailable.remove(pool.id());
            return true;
        } catch (IOException | SecurityException e) {
            unavailable.put(pool.id(), "Volume identity or mount unavailable");
            return false;
        }
    }
    private PoolIdentity enroll(Pool pool) throws IOException {
        Path marker = markerPath(pool);
        if (!Files.exists(marker, LinkOption.NOFOLLOW_LINKS)) {
            byte[] bytes = new byte[32]; new SecureRandom().nextBytes(bytes);
            byte[] content = Base64.getUrlEncoder().withoutPadding().encode(bytes);
            try {
                try (var channel = Files.newByteChannel(marker, Set.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS),
                        PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))) {
                    var buffer = java.nio.ByteBuffer.wrap(content);
                    while (buffer.hasRemaining()) channel.write(buffer);
                }
            } catch (UnsupportedOperationException e) {
                Files.write(marker, content, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            } catch (java.nio.file.FileAlreadyExistsException ignored) { /* Another startup enrolled the same pool. */ }
        }
        PoolIdentity identity = new PoolIdentity(pool.path().toString(), readMarker(marker), fingerprint(pool.path()));
        try { db.update("INSERT INTO vision_pool_identity(pool_id,real_root,marker_token,store_fingerprint) VALUES(?,?,?,?)", pool.id(), identity.root(), identity.marker(), identity.fileStore()); }
        catch (org.springframework.dao.DuplicateKeyException e) {
            identity = db.queryForObject("SELECT real_root,marker_token,store_fingerprint FROM vision_pool_identity WHERE pool_id=?",
                (rs, row) -> new PoolIdentity(rs.getString(1), rs.getString(2), rs.getString(3)), pool.id());
        }
        identities.put(pool.id(), identity);
        return identity;
    }
    private Path markerPath(Pool pool) { return pool.path().resolve(".exvision-pool-" + pool.id()); }
    private String readMarker(Path marker) throws IOException {
        if (!Files.isRegularFile(marker, LinkOption.NOFOLLOW_LINKS) || Files.size(marker) != 43) throw new IOException("Invalid volume marker");
        String value = Files.readString(marker, java.nio.charset.StandardCharsets.US_ASCII);
        if (!value.matches("[A-Za-z0-9_-]{43}")) throw new IOException("Invalid volume marker");
        return value;
    }
    private String fingerprint(Path root) throws IOException {
        FileStore store = Files.getFileStore(root);
        return store.name() + "\n" + store.type();
    }
    public long usable(Pool pool) { if (!writable(pool)) return 0; try { return Files.getFileStore(pool.path()).getUsableSpace(); } catch (IOException e) { return 0; } }
    public long total(Pool pool) { if (!writable(pool)) return 0; try { return Files.getFileStore(pool.path()).getTotalSpace(); } catch (IOException e) { return 0; } }
    public boolean underPressure(Pool pool) { long total = total(pool); return total == 0 || usable(pool) < total * (reservePercent / 100.0); }
    public boolean canRecord(Pool pool) { return writable(pool) && !underPressure(pool); }
    public synchronized Map<String, Object> update(int reserve, boolean retention) {
        if (reserve < 1 || reserve > 50) throw ApiException.badRequest("Reserve must be between 1% and 50%");
        set("reservePercent", String.valueOf(reserve)); set("retentionEnabled", String.valueOf(retention));
        reservePercent = reserve; retentionEnabled = retention; return summary();
    }
    private void set(String key, String value) {
        if (db.update("UPDATE vision_storage_setting SET setting_value=? WHERE setting_key=?", value, key) == 0)
            db.update("INSERT INTO vision_storage_setting (setting_key,setting_value) VALUES (?,?)", key, value);
    }
    public Map<String, Object> summary() {
        List<Map<String, Object>> items = new ArrayList<>(); List<String> warnings = new ArrayList<>();
        Set<FileStore> counted = new HashSet<>(); long total = 0, free = 0, recorded = 0;
        for (Pool pool : pools) {
            long bytes = indexedBytes(pool.id()); recorded += bytes;
            long poolTotal = total(pool), poolFree = usable(pool);
            try { if (writable(pool) && counted.add(Files.getFileStore(pool.path()))) { total += poolTotal; free += poolFree; } } catch (IOException ignored) {}
            if (!writable(pool)) warnings.add("Storage pool unavailable: " + pool.name() + "; verify the original mount and volume marker before recording resumes");
            else if (underPressure(pool)) warnings.add("Storage reserve reached: " + pool.name() + "; recording is paused unless retention frees space");
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", pool.id()); item.put("name", pool.name()); item.put("path", pool.path().toString());
            item.put("totalBytes", poolTotal); item.put("usableBytes", poolFree); item.put("recordingBytes", bytes); item.put("available", writable(pool)); items.add(item);
        }
        return Map.of("totalBytes", total, "usableBytes", free, "recordingBytes", recorded, "reservePercent", reservePercent,
            "retentionEnabled", retentionEnabled, "pools", items, "warnings", warnings);
    }
    private long indexedBytes(String poolId) {
        try { Long value = db.queryForObject("SELECT COALESCE(SUM(file_bytes),0) FROM vision_segment WHERE pool_id=?", Long.class, poolId); return value == null ? 0 : value; }
        catch (org.springframework.dao.DataAccessException e) { return 0; }
    }
    /** Only regular files below an explicitly configured recording root are ever served or deleted. */
    public Path trustedFile(String poolId, String relative) throws IOException {
        Pool pool = pools.stream().filter(p -> p.id().equals(poolId)).findFirst().orElseThrow(() -> new IOException("Storage pool is unavailable"));
        if (!writable(pool)) throw new IOException("Recording volume is unavailable or its mount identity changed");
        Path candidate = pool.path().resolve(relative).normalize();
        if (!candidate.startsWith(pool.path()) || !Files.isRegularFile(candidate, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Recording file is unavailable");
        Path real = candidate.toRealPath();
        if (!real.startsWith(pool.path())) throw new IOException("Recording path leaves its storage pool");
        Path walk = candidate;
        while (!walk.equals(pool.path())) { if (Files.isSymbolicLink(walk)) throw new IOException("Recording symlinks are not allowed"); walk = walk.getParent(); }
        return real;
    }
}
