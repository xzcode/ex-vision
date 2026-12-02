package io.exvision.media;

import io.exvision.camera.CameraService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

@RestController
public class MediaController {
    private final MediaService media;
    private final MediaSettings settings;
    private final MediaTokenService tokens;
    private final CameraService cameras;
    public MediaController(MediaService media, MediaSettings settings, MediaTokenService tokens, CameraService cameras) {
        this.media = media; this.settings = settings; this.tokens = tokens; this.cameras = cameras;
    }
    @GetMapping("/api/cameras/{id}/stream") public Mono<Map<String, Object>> stream(@PathVariable String id, @RequestParam(defaultValue = "main") String quality) {
        return Mono.fromCallable(() -> media.stream(id, quality)).subscribeOn(Schedulers.boundedElastic());
    }
    @PostMapping("/api/cameras/{id}/reconnect") public Mono<Map<String, Object>> reconnect(@PathVariable String id) {
        return Mono.fromCallable(() -> media.reconnect(id)).subscribeOn(Schedulers.boundedElastic());
    }
    @GetMapping("/api/streams/status") public Mono<Map<String, Map<String, Object>>> statuses() {
        return Mono.fromCallable(media::statuses).subscribeOn(Schedulers.boundedElastic());
    }
    @PostMapping("/internal/media/auth") public Mono<ResponseEntity<Map<String, Object>>> authorize(@RequestBody Map<String, Object> request) {
        return Mono.fromCallable(() -> check(request)).subscribeOn(Schedulers.boundedElastic());
    }
    private ResponseEntity<Map<String, Object>> check(Map<String, Object> body) {
        String user = value(body, "user"), password = value(body, "password"), action = value(body, "action"), path = value(body, "path");
        boolean internal = MessageDigest.isEqual(settings.secret.getBytes(StandardCharsets.UTF_8), password.getBytes(StandardCharsets.UTF_8));
        if ("vision-service".equals(user) && internal && java.util.Set.of("api", "read", "playback").contains(action)) return ResponseEntity.ok(Map.of());
        if (settings.allowTestPublish && "vision-test".equals(user) && internal && "publish".equals(action) && path.startsWith("fixture")) return ResponseEntity.ok(Map.of());
        if (!"read".equals(action)) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of());
        String token = value(body, "token");
        if (token.isBlank()) {
            for (String parameter : value(body, "query").split("&")) {
                int equals = parameter.indexOf('=');
                if (equals > 0 && "token".equals(parameter.substring(0, equals))) {
                    try { token = URLDecoder.decode(parameter.substring(equals + 1), StandardCharsets.UTF_8); } catch (IllegalArgumentException ignored) {}
                }
            }
        }
        Instant expiry = tokens.validate(token, path);
        if (expiry != null) {
            try {
                String raw = path.substring(4, 36);
                String id = raw.substring(0, 8) + "-" + raw.substring(8, 12) + "-" + raw.substring(12, 16) + "-" + raw.substring(16, 20) + "-" + raw.substring(20);
                if (cameras.get(UUID.fromString(id).toString()).enabled()) return ResponseEntity.ok(Map.of("expireAt", expiry.toString()));
            } catch (RuntimeException ignored) {}
        }
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of());
    }
    private String value(Map<String, Object> body, String name) { Object value = body.get(name); return value instanceof String s ? s : ""; }
}
