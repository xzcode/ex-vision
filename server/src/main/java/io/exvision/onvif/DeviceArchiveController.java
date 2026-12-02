package io.exvision.onvif;

import io.exvision.auth.AuthController;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

@RestController
@RequestMapping("/api/cameras/{cameraId}/archive")
public class DeviceArchiveController {
    private final DeviceArchiveService archives;
    public DeviceArchiveController(DeviceArchiveService archives){this.archives=archives;}
    @GetMapping("/recordings")public Mono<DeviceArchiveService.Catalog> recordings(@PathVariable String cameraId){return Mono.fromCallable(()->archives.recordings(cameraId)).subscribeOn(Schedulers.boundedElastic());}
    @PostMapping("/replay")public Mono<DeviceArchiveService.Ticket> prepare(@PathVariable String cameraId,@RequestBody DeviceArchiveService.ReplayRequest request,ServerWebExchange exchange){return Mono.fromCallable(()->archives.prepare(cameraId,request,AuthController.cookie(exchange))).subscribeOn(Schedulers.boundedElastic());}
    @GetMapping("/replay/{ticket}")public Mono<Void> replay(@PathVariable String cameraId,@PathVariable String ticket,ServerWebExchange exchange){
        return Mono.using(()->archives.claim(cameraId,ticket,AuthController.cookie(exchange)),replay->{exchange.getResponse().getHeaders().setContentType(MediaType.valueOf("video/mp4"));exchange.getResponse().getHeaders().setCacheControl("no-store");return exchange.getResponse().writeWith(DataBufferUtils.readInputStream(()->archives.stream(replay),exchange.getResponse().bufferFactory(),65536).subscribeOn(Schedulers.boundedElastic()));},replay->Schedulers.boundedElastic().schedule(replay::close)).subscribeOn(Schedulers.boundedElastic());
    }
    @PostMapping("/replay/{ticket}/stop")public Mono<ResponseEntity<Void>> stop(@PathVariable String cameraId,@PathVariable String ticket,ServerWebExchange exchange){return Mono.fromCallable(()->{archives.stop(cameraId,ticket,AuthController.cookie(exchange));return ResponseEntity.noContent().<Void>build();}).subscribeOn(Schedulers.boundedElastic());}
}
