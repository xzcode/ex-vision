package io.exvision.camera;

import io.exvision.common.ApiException;
import java.util.ArrayList;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

@RestController
@RequestMapping("/api/cameras")
public class CameraController {
    private final CameraService cameras;
    public CameraController(CameraService cameras) { this.cameras = cameras; }
    @GetMapping
    public Mono<List<Camera>> list() { return Mono.fromCallable(cameras::list).subscribeOn(Schedulers.boundedElastic()); }
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Mono<Camera> create(@RequestBody CameraRequest request) { return Mono.fromCallable(() -> cameras.create(request)).subscribeOn(Schedulers.boundedElastic()); }
    @PutMapping("/{id}")
    public Mono<Camera> update(@PathVariable String id, @RequestBody CameraRequest request) { return Mono.fromCallable(() -> cameras.update(id, request)).subscribeOn(Schedulers.boundedElastic()); }
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public Mono<Void> delete(@PathVariable String id) { return Mono.fromRunnable(() -> cameras.delete(id)).subscribeOn(Schedulers.boundedElastic()).then(); }
    @PostMapping("/import")
    public Mono<ImportResult> importCameras(@RequestBody ImportRequest request) {
        return Mono.fromCallable(() -> {
            if (request.cameras() == null || request.cameras().size() > 1000) throw ApiException.badRequest("Import up to 1000 devices per request; additional batches are supported.");
            List<Camera> imported = new ArrayList<>();
            List<ImportError> errors = new ArrayList<>();
            for (int i = 0; i < request.cameras().size(); i++) {
                try { imported.add(cameras.create(request.cameras().get(i))); }
                catch (ApiException e) { errors.add(new ImportError(i, e.getMessage())); }
                catch (Exception e) { errors.add(new ImportError(i, "The device could not be saved.")); }
            }
            return new ImportResult(imported, errors);
        }).subscribeOn(Schedulers.boundedElastic());
    }
    public record ImportRequest(List<CameraRequest> cameras) { }
    public record ImportError(int index, String message) { }
    public record ImportResult(List<Camera> imported, List<ImportError> errors) { }
}
