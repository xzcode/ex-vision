package io.exvision.onvif;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

@RestController
@RequestMapping("/api/cameras/{id}/control")
public class DeviceControlController {
    private final DeviceControlService control;
    public DeviceControlController(DeviceControlService control){this.control=control;}
    @GetMapping("/capabilities") public Mono<DeviceControlService.Capabilities> capabilities(@PathVariable String id){return Mono.fromCallable(()->control.inspect(id)).subscribeOn(Schedulers.boundedElastic());}
    @PostMapping("/move") @ResponseStatus(HttpStatus.NO_CONTENT) public Mono<Void> move(@PathVariable String id,@RequestBody DeviceControlService.Move m){return Mono.fromRunnable(()->control.move(id,m)).subscribeOn(Schedulers.boundedElastic()).then();}
    @PostMapping("/stop") @ResponseStatus(HttpStatus.NO_CONTENT) public Mono<Void> stop(@PathVariable String id,@RequestBody DeviceControlService.PresetRequest r){return Mono.fromRunnable(()->control.stop(id,r.profileToken())).subscribeOn(Schedulers.boundedElastic()).then();}
    @GetMapping("/presets") public Mono<List<DeviceControlService.Preset>> presets(@PathVariable String id,@RequestParam String profile){return Mono.fromCallable(()->control.presets(id,profile)).subscribeOn(Schedulers.boundedElastic());}
    @PostMapping("/presets") public Mono<DeviceControlService.Preset> save(@PathVariable String id,@RequestBody DeviceControlService.PresetRequest r){return Mono.fromCallable(()->control.savePreset(id,r)).subscribeOn(Schedulers.boundedElastic());}
    @PostMapping("/presets/goto") @ResponseStatus(HttpStatus.NO_CONTENT) public Mono<Void> go(@PathVariable String id,@RequestBody DeviceControlService.PresetRequest r){return Mono.fromRunnable(()->control.presetAction(id,r,false)).subscribeOn(Schedulers.boundedElastic()).then();}
    @PostMapping("/presets/remove") @ResponseStatus(HttpStatus.NO_CONTENT) public Mono<Void> remove(@PathVariable String id,@RequestBody DeviceControlService.PresetRequest r){return Mono.fromRunnable(()->control.presetAction(id,r,true)).subscribeOn(Schedulers.boundedElastic()).then();}
}
