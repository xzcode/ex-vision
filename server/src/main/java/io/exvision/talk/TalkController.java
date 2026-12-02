package io.exvision.talk;

import io.exvision.auth.AuthController;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

@RestController
@RequestMapping("/api/cameras/{cameraId}/talk")
public class TalkController {
    private final TalkService talk;
    public TalkController(TalkService talk){this.talk=talk;}
    @PostMapping("/start")
    public Mono<TalkService.Ticket> start(@PathVariable String cameraId,ServerWebExchange exchange){
        String cookie=AuthController.cookie(exchange);
        return Mono.fromCallable(()->talk.start(cameraId,cookie)).subscribeOn(Schedulers.boundedElastic());
    }
    @PostMapping(value="/{id}/audio",consumes=MediaType.APPLICATION_OCTET_STREAM_VALUE)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public Mono<Void> audio(@PathVariable String cameraId,@PathVariable String id,@RequestBody byte[] pcm,ServerWebExchange exchange){
        String cookie=AuthController.cookie(exchange);
        return Mono.fromRunnable(()->talk.send(cameraId,id,cookie,pcm)).subscribeOn(Schedulers.boundedElastic()).then();
    }
    @PostMapping("/{id}/stop")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public Mono<Void> stop(@PathVariable String cameraId,@PathVariable String id,ServerWebExchange exchange){
        String cookie=AuthController.cookie(exchange);
        return Mono.fromRunnable(()->talk.stop(cameraId,id,cookie)).subscribeOn(Schedulers.boundedElastic()).then();
    }
}
