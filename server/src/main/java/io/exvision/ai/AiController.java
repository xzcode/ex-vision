package io.exvision.ai;

import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

@RestController
@RequestMapping("/api/ai")
public class AiController {
    private final AiService ai;
    public AiController(AiService ai){this.ai=ai;}
    @GetMapping("/status") public Mono<AiService.Status> status(){return Mono.fromCallable(ai::status).subscribeOn(Schedulers.boundedElastic());}
    @GetMapping("/rules") public Mono<List<AiService.Rule>> rules(@RequestParam(required=false)String cameraId){return Mono.fromCallable(()->ai.rules(cameraId)).subscribeOn(Schedulers.boundedElastic());}
    @PostMapping("/rules") public Mono<AiService.Rule> create(@RequestBody AiService.Rule rule){return Mono.fromCallable(()->ai.save(null,rule)).subscribeOn(Schedulers.boundedElastic());}
    @PutMapping("/rules/{id}") public Mono<AiService.Rule> update(@PathVariable String id,@RequestBody AiService.Rule rule){return Mono.fromCallable(()->ai.save(id,rule)).subscribeOn(Schedulers.boundedElastic());}
    @DeleteMapping("/rules/{id}") @ResponseStatus(HttpStatus.NO_CONTENT) public Mono<Void> delete(@PathVariable String id){return Mono.fromRunnable(()->ai.delete(id)).subscribeOn(Schedulers.boundedElastic()).then();}
    @GetMapping("/detections") public Mono<List<AiService.Hit>> detections(@RequestParam(required=false)String cameraId,@RequestParam(defaultValue="50")int limit,@RequestParam(defaultValue="0")int offset){return Mono.fromCallable(()->ai.detections(cameraId,limit,offset)).subscribeOn(Schedulers.boundedElastic());}
}
