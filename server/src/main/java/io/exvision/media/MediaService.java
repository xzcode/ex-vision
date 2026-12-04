package io.exvision.media;

import io.exvision.camera.Camera;
import io.exvision.alarm.AlarmService;
import io.exvision.alarm.AlarmActions;
import io.exvision.camera.CameraService;
import io.exvision.storage.StorageService;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class MediaService {
    private final MediaEngine engine;
    private final MediaSettings settings;
    private final CameraService cameras;
    private final StorageService storage;
    private final MediaTokenService tokens;
    private final AlarmService alarms;
    private final AlarmActions actions;
    private volatile Set<String> monitoredPaths = Set.of();
    private final Map<String, Map<String, Object>> applied = new HashMap<>();
    private volatile Map<String, Map<String, Object>> states = Map.of();
    private volatile boolean online;
    private volatile String warning = "Waiting for the media engine";
    public MediaService(MediaEngine engine, MediaSettings settings, CameraService cameras, StorageService storage, MediaTokenService tokens, AlarmService alarms, AlarmActions actions) {
        this.engine = engine; this.settings = settings; this.cameras = cameras; this.storage = storage; this.tokens = tokens; this.alarms = alarms; this.actions = actions;
    }
    public static String path(String cameraId, boolean sub) { return "cam_" + cameraId.replace("-", "") + (sub ? "_sub" : ""); }
    public boolean online() { return online; }
    public boolean serverRecordingEnabled() { return settings.serverRecordingEnabled; }
    public String warning() { return warning; }
    @Scheduled(fixedDelayString = "${VISION_RECONCILE_MS:3000}", initialDelay = 1000)
    public synchronized void reconcile() {
        try {
            Set<String> existing = new HashSet<>(engine.configuredPaths());
            Set<String> wanted = new HashSet<>();
            List<Camera> all = cameras.list();
            Set<String> requestedMonitoring = alarms.monitoredStreams();
            Set<String> bufferedCameras = settings.serverRecordingEnabled ? actions.bufferedCameras() : Set.of();
            Set<String> activeMonitoring = new HashSet<>();
            List<String> problems = new ArrayList<>();
            for (Camera camera : all) {
                if (!camera.enabled()) continue;
                try {
                    // The deployment gate is authoritative, including old saved camera/alarm policies.
                    boolean archive = settings.serverRecordingEnabled && RecordingSchedule.active(camera.recordingMode(), camera.scheduleDays(), camera.scheduleStart(), camera.scheduleEnd(), camera.timezone(), Instant.now());
                    boolean buffered = settings.serverRecordingEnabled && !archive && bufferedCameras.contains(camera.id());
                    StorageService.Pool pool = (archive || buffered) ? storage.poolFor(camera.id()) : null;
                    boolean recording = pool != null && storage.canRecord(pool);
                    String name = path(camera.id(), false); wanted.add(name);
                    Map<String, Object> conf = new LinkedHashMap<>();
                    conf.put("source", cameras.sourceUrl(camera.id(), false)); conf.put("rtspTransport", "tcp");
                    boolean monitor = requestedMonitoring.contains(camera.id());
                    conf.put("sourceOnDemand", !recording && !monitor); conf.put("record", recording); conf.put("recordFormat", "fmp4");
                    if (pool != null) conf.put("recordPath", pool.path().resolve(buffered ? "buf_%path" : "%path").resolve("%Y-%m-%d_%H-%M-%S-%f").toString().replace('\\', '/'));
                    conf.put("recordPartDuration", "1s"); conf.put("recordSegmentDuration", (buffered ? Math.min(5, settings.segmentSeconds) : settings.segmentSeconds) + "s"); conf.put("recordDeleteAfter", "0s");
                    apply(name, conf, existing.contains(name));
                    if (monitor) activeMonitoring.add(camera.id());
                    if (camera.subStreamUrl() != null && !camera.subStreamUrl().isBlank()) {
                        String sub = path(camera.id(), true); wanted.add(sub);
                        apply(sub, Map.of("source", cameras.sourceUrl(camera.id(), true), "sourceOnDemand", true, "rtspTransport", "tcp", "record", false), existing.contains(sub));
                    }
                } catch (Exception e) { problems.add("Cannot apply camera configuration: " + camera.name()); }
            }
            for (String name : existing) if (name.matches("cam_[a-f0-9]{32}(_sub)?") && !wanted.contains(name)) { engine.deletePath(name); applied.remove(name); }
            Map<String, Map<String, Object>> fresh = new HashMap<>();
            for (Map<String, Object> state : engine.paths()) fresh.put(String.valueOf(state.get("name")), state);
            states = Map.copyOf(fresh); monitoredPaths = Set.copyOf(activeMonitoring); online = true; warning = String.join("; ", problems);
        } catch (Exception e) { applied.clear(); online = false; monitoredPaths = Set.of(); warning = "Media engine unavailable; verify the service, address and shared credential"; }
    }
    private void apply(String name, Map<String, Object> config, boolean exists) {
        if (!exists || !config.equals(applied.get(name))) { engine.putPath(name, config, exists); applied.put(name, Map.copyOf(config)); }
    }
    public Map<String, Object> stream(String cameraId, String quality) {
        Camera camera = cameras.get(cameraId);
        if (!camera.enabled()) throw new ResponseStatusException(HttpStatus.CONFLICT, "This camera is disabled");
        if (!"main".equals(quality) && !"sub".equals(quality)) throw new IllegalArgumentException("Quality must be main or sub");
        boolean sub = "sub".equals(quality) && camera.subStreamUrl() != null && !camera.subStreamUrl().isBlank();
        String path = path(cameraId, sub);
        synchronized (this) { if (!applied.containsKey(path)) reconcile(); }
        MediaTokenService.Ticket ticket = tokens.issue(path);
        return Map.of("cameraId", cameraId, "status", state(camera).get("status"), "path", path,
            "whepUrl", settings.publicWebrtc + "/" + path + "/whep",
            "hlsUrl", settings.publicHls + "/" + path + "/index.m3u8?token=" + ticket.token(),
            "token", ticket.token(), "expiresAt", ticket.expiresAt(), "message", online ? "" : warning);
    }
    public synchronized Map<String, Object> reconnect(String id) {
        cameras.get(id);
        for (boolean sub : List.of(false, true)) { String name = path(id, sub); engine.deletePath(name); applied.remove(name); }
        reconcile(); return state(cameras.get(id));
    }
    public Map<String, Map<String, Object>> statuses() {
        Map<String, Map<String, Object>> result = new LinkedHashMap<>();
        for (Camera camera : cameras.list()) result.put(camera.id(), state(camera));
        return result;
    }
    /** Null means the engine or monitored path is not currently observable, not that the camera is offline. */
    public Boolean monitoredStreamReady(String id) {
        if (!online || !monitoredPaths.contains(id)) return null;
        return Boolean.TRUE.equals(states.getOrDefault(path(id,false),Map.of()).get("ready"));
    }
    public boolean isRecording(String id) { return online && Boolean.TRUE.equals(states.getOrDefault(path(id, false), Map.of()).get("recording")); }
    public synchronized boolean isRecordingInPool(String id, StorageService.Pool pool) {
        return isRecordingDirectory(id,pool,path(id,false)) || isRecordingDirectory(id,pool,"buf_"+path(id,false));
    }
    public synchronized boolean isRecordingDirectory(String id, StorageService.Pool pool,String directory) {
        Object configured = applied.getOrDefault(path(id, false), Map.of()).get("recordPath");
        if(!(configured instanceof String value))return false;
        String expected = pool.path().resolve(directory).resolve("%Y-%m-%d_%H-%M-%S-%f").toString().replace('\\', '/');
        return isRecording(id) && expected.equals(value.replace("%path",path(id,false)));
    }
    private Map<String, Object> state(Camera camera) {
        Map<String, Object> state = states.getOrDefault(path(camera.id(), false), Map.of());
        boolean ready = online && Boolean.TRUE.equals(state.get("ready"));
        String status = !camera.enabled() ? "DISABLED" : !online ? "OFFLINE" : ready ? "ONLINE" : "CONNECTING";
        Object tracks = state.getOrDefault("tracks", List.of()); if (tracks == null) tracks = List.of();
        Object received = state.getOrDefault("bytesReceived", 0L); if (received == null) received = 0L;
        return Map.of("status", status, "recording", online && Boolean.TRUE.equals(state.get("recording")), "tracks", tracks, "bytesReceived", received);
    }
}
