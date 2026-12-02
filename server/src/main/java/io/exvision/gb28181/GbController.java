package io.exvision.gb28181;

import java.time.Instant;
import java.util.*;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

@RestController
@RequestMapping("/api/gb28181")
public class GbController {
    private final GbService service;private final GbRepository repo;
    public GbController(GbService service,GbRepository repo){this.service=service;this.repo=repo;}
    @GetMapping("/status")public Mono<GbService.Status> status(){return op(service::status);}
    @GetMapping("/devices")public Mono<List<GbService.DeviceState>> devices(){return op(service::devices);}
    @PutMapping("/devices")public Mono<GbRepository.Device> provision(@RequestBody GbRepository.Provision request){return op(()->service.provision(request));}
    @DeleteMapping("/devices/{id}")public Mono<ResponseEntity<Void>> delete(@PathVariable String id){return op(()->{service.delete(id);return ResponseEntity.noContent().build();});}
    @GetMapping("/devices/{id}/channels")public Mono<List<GbRepository.Channel>> channels(@PathVariable String id){return op(()->repo.channels(id));}
    @PostMapping("/devices/{id}/catalog")public Mono<Map<String,Object>> catalog(@PathVariable String id){return op(()->service.catalog(id));}
    @GetMapping("/devices/{id}/channels/{channel}/recordings")public Mono<GbService.ArchiveResult> recordings(@PathVariable String id,@PathVariable String channel,@RequestParam Instant start,@RequestParam Instant end){return op(()->service.recordings(id,channel,start,end));}
    @PostMapping("/devices/{id}/channels/{channel}/play")public Mono<GbService.Playback> play(@PathVariable String id,@PathVariable String channel,@RequestBody(required=false) GbService.PlayRequest range){return op(()->service.play(id,channel,range));}
    @GetMapping("/sessions")public Mono<List<GbService.Playback>> sessions(){return op(service::sessions);}
    @PostMapping("/sessions/{id}/stop")public Mono<ResponseEntity<Void>> stop(@PathVariable String id){return op(()->{service.stop(id);return ResponseEntity.noContent().build();});}
    private static <T>Mono<T> op(java.util.concurrent.Callable<T> action){return Mono.fromCallable(action).subscribeOn(Schedulers.boundedElastic());}
}
