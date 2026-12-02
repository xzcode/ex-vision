package io.exvision.recording;

import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.core.ResolvableType;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.codec.ResourceHttpMessageWriter;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.time.Instant;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api")
public class RecordingController {
    private final RecordingService recordings;
    private final ExportService exports;
    public RecordingController(RecordingService recordings, ExportService exports) { this.recordings = recordings; this.exports = exports; }
    @GetMapping("/recordings") public Mono<Map<String, Object>> recordings(@RequestParam String cameraId, @RequestParam Instant start, @RequestParam Instant end) {
        return Mono.fromCallable(() -> recordings.query(cameraId, start, end)).subscribeOn(Schedulers.boundedElastic());
    }
    private record OpenRecording(RecordingService.Segment segment, Resource resource) {}
    @GetMapping("/recordings/{id}/file") public Mono<Void> recording(@PathVariable String id, ServerWebExchange exchange) {
        return Mono.using(() -> {
            synchronized (recordings) {
                var segment = recordings.get(id);
                Resource resource = new FileSystemResource(recordings.file(segment));
                recordings.lease(List.of(segment));
                return new OpenRecording(segment, resource);
            }
        }, open -> {
            exchange.getResponse().getHeaders().setCacheControl("no-store");
            return new ResourceHttpMessageWriter().write(Mono.just(open.resource()), ResolvableType.forClass(Resource.class), ResolvableType.forClass(Resource.class),
                MediaType.valueOf("video/mp4"), exchange.getRequest(), exchange.getResponse(), Map.of());
        }, open -> Schedulers.boundedElastic().schedule(() -> recordings.release(List.of(open.segment()))))
            .subscribeOn(Schedulers.boundedElastic());
    }
    public record ExportRequest(String cameraId, Instant start, Instant end) {}
    @PostMapping("/exports") public Mono<Map<String, Object>> create(@RequestBody ExportRequest body) {
        return Mono.fromCallable(() -> exports.create(body.cameraId(), body.start(), body.end()).view()).subscribeOn(Schedulers.boundedElastic());
    }
    @GetMapping("/exports") public Mono<List<Map<String, Object>>> exports() { return Mono.fromCallable(exports::list).subscribeOn(Schedulers.boundedElastic()); }
    @GetMapping("/exports/{id}") public Mono<Map<String, Object>> export(@PathVariable String id) { return Mono.fromCallable(() -> exports.get(id).view()).subscribeOn(Schedulers.boundedElastic()); }
    @GetMapping("/exports/{id}/file") public Mono<ResponseEntity<Resource>> download(@PathVariable String id) {
        return Mono.fromCallable(() -> ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.valueOf("video/mp4"))
            .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"EX-Vision-" + java.util.UUID.fromString(id) + ".mp4\"")
            .body((Resource) new FileSystemResource(exports.file(id)))).subscribeOn(Schedulers.boundedElastic());
    }
    @DeleteMapping("/exports/{id}") public Mono<ResponseEntity<Void>> delete(@PathVariable String id) {
        return Mono.fromCallable(() -> { exports.delete(id); return ResponseEntity.noContent().<Void>build(); }).subscribeOn(Schedulers.boundedElastic());
    }
}
