package io.exvision.storage;

import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import java.util.Map;

@RestController
@RequestMapping("/api/storage")
public class StorageController {
    private final StorageService storage;
    public StorageController(StorageService storage) { this.storage = storage; }
    public record Update(int reservePercent, boolean retentionEnabled) {}
    @GetMapping public Mono<Map<String, Object>> get() { return Mono.fromCallable(storage::summary).subscribeOn(Schedulers.boundedElastic()); }
    @PutMapping public Mono<Map<String, Object>> update(@RequestBody Update body) {
        return Mono.fromCallable(() -> storage.update(body.reservePercent(), body.retentionEnabled())).subscribeOn(Schedulers.boundedElastic());
    }
}
