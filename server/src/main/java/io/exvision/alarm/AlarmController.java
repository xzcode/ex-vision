package io.exvision.alarm;
import io.exvision.onvif.OnvifEventService;
import java.util.List;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
@RestController
@RequestMapping("/api")
public class AlarmController{
    private final AlarmService alarms;private final OnvifEventService events;
    public AlarmController(AlarmService alarms,OnvifEventService events){this.alarms=alarms;this.events=events;}
    @GetMapping("/alarms") public Mono<List<AlarmService.Alarm>> list(@RequestParam(required=false) String cameraId,@RequestParam(defaultValue="false") boolean unacknowledged,@RequestParam(defaultValue="50") int limit,@RequestParam(defaultValue="0") int offset){return Mono.fromCallable(()->alarms.list(cameraId,unacknowledged,limit,offset)).subscribeOn(Schedulers.boundedElastic());}
    @PostMapping("/alarms/{id}/acknowledge") public Mono<AlarmService.Alarm> acknowledge(@PathVariable String id){return Mono.fromCallable(()->alarms.acknowledge(id)).subscribeOn(Schedulers.boundedElastic());}
    @GetMapping("/cameras/{id}/alarm-rule") public Mono<AlarmService.Rule> rule(@PathVariable String id){return Mono.fromCallable(()->alarms.getRule(id)).subscribeOn(Schedulers.boundedElastic());}
    @PutMapping("/cameras/{id}/alarm-rule") public Mono<AlarmService.Rule> saveRule(@PathVariable String id,@RequestBody AlarmService.Rule r){return Mono.fromCallable(()->alarms.saveRule(id,r)).subscribeOn(Schedulers.boundedElastic());}
    @GetMapping("/cameras/{id}/event-health") public Mono<OnvifEventService.Health> health(@PathVariable String id){return Mono.fromCallable(()->events.health(id)).subscribeOn(Schedulers.boundedElastic());}
}
