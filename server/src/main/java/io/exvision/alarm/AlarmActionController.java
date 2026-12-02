package io.exvision.alarm;

import java.util.List;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

@RestController
@RequestMapping("/api")
public class AlarmActionController {
    private final AlarmActions actions;private final NotificationService notifications;
    public AlarmActionController(AlarmActions actions,NotificationService notifications){this.actions=actions;this.notifications=notifications;}
    @GetMapping("/cameras/{id}/alarm-actions") public Mono<AlarmActions.Settings> settings(@PathVariable String id){return Mono.fromCallable(()->actions.get(id)).subscribeOn(Schedulers.boundedElastic());}
    @PutMapping("/cameras/{id}/alarm-actions") public Mono<AlarmActions.Settings> save(@PathVariable String id,@RequestBody AlarmActions.Settings input){return Mono.fromCallable(()->actions.save(id,input)).subscribeOn(Schedulers.boundedElastic());}
    @GetMapping("/notifications/webhook") public Mono<NotificationService.Configuration> configuration(){return Mono.fromCallable(notifications::config).subscribeOn(Schedulers.boundedElastic());}
    @PutMapping("/notifications/webhook") public Mono<NotificationService.Configuration> configure(@RequestBody NotificationService.Input input){return Mono.fromCallable(()->notifications.configure(input)).subscribeOn(Schedulers.boundedElastic());}
    @GetMapping("/notifications/deliveries") public Mono<List<NotificationService.Delivery>> history(){return Mono.fromCallable(notifications::history).subscribeOn(Schedulers.boundedElastic());}
}
