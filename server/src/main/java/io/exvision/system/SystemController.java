package io.exvision.system;

import io.exvision.camera.CameraService;
import io.exvision.media.MediaService;
import io.exvision.recording.RecordingService;
import io.exvision.storage.StorageService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import java.util.ArrayList;
import java.util.Map;

@RestController
public class SystemController {
    private final MediaService media;
    private final CameraService cameras;
    private final StorageService storage;
    private final RecordingService recordings;
    public SystemController(MediaService media, CameraService cameras, StorageService storage, RecordingService recordings) {
        this.media = media; this.cameras = cameras; this.storage = storage; this.recordings = recordings;
    }
    @GetMapping("/api/system") public Mono<Map<String, Object>> status() {
        return Mono.fromCallable(() -> {
            var states = media.statuses(); var warnings = new ArrayList<String>();
            if (!media.warning().isBlank()) warnings.add(media.warning());
            if (!recordings.warning().isBlank()) warnings.add(recordings.warning());
            return Map.<String, Object>of("version", "0.9.0", "mediaOnline", media.online(), "mediaVersion", "1.22.x adapter",
                "cameraCount", cameras.list().size(), "onlineCount", states.values().stream().filter(s -> "ONLINE".equals(s.get("status"))).count(),
                "serverRecordingEnabled", media.serverRecordingEnabled(), "recordingCount", states.values().stream().filter(s -> Boolean.TRUE.equals(s.get("recording"))).count(), "storage", storage.summary(), "warnings", warnings);
        }).subscribeOn(Schedulers.boundedElastic());
    }
}
