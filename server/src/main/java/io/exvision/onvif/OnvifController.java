package io.exvision.onvif;

import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

@RestController
@RequestMapping("/api/onvif")
public class OnvifController {
    private final OnvifService service;
    public OnvifController(OnvifService service) { this.service = service; }
    @PostMapping("/discover")
    public Mono<OnvifService.DiscoveryResult> discover() { return Mono.fromCallable(service::discover).subscribeOn(Schedulers.boundedElastic()); }
    @PostMapping("/profiles")
    public Mono<OnvifService.ProfilesResult> profiles(@RequestBody OnvifService.ProfilesRequest request) { return Mono.fromCallable(() -> service.profiles(request)).subscribeOn(Schedulers.boundedElastic()); }
}
