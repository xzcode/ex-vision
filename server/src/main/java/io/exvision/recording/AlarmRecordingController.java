package io.exvision.recording;

import io.exvision.alarm.AlarmActions;
import io.exvision.alarm.AlarmService;
import java.time.Instant;
import java.util.*;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

@RestController
@RequestMapping("/api/alarms")
public class AlarmRecordingController {
    private final AlarmActions actions;private final AlarmService alarms;private final RecordingService recordings;
    public AlarmRecordingController(AlarmActions actions,AlarmService alarms,RecordingService recordings){this.actions=actions;this.alarms=alarms;this.recordings=recordings;}
    @GetMapping("/{id}/recording") public Mono<Map<String,Object>> recording(@PathVariable String id) {
        return Mono.fromCallable(()->{
            alarms.get(id);
            var window=actions.window(id);
            if(window.isEmpty())return Map.<String,Object>of("state","NOT_REQUESTED","segments",List.of());
            var w=window.get();var indexed=recordings.between(w.cameraId(),w.start(),w.end());
            List<RecordingService.Segment> segments=new ArrayList<>();
            for(var segment:indexed){try{recordings.file(segment);segments.add(segment);}catch(RuntimeException unavailable){/* Preserve index and report unavailable storage honestly. */}}
            int unavailable=indexed.size()-segments.size();
            long covered=0,cursor=w.start().toEpochMilli();boolean gaps=false;
            for(var segment:segments){
                long a=Math.max(w.start().toEpochMilli(),segment.start().toEpochMilli()),b=Math.min(w.end().toEpochMilli(),segment.end().toEpochMilli());
                if(a>cursor+750)gaps=true;
                if(b>Math.max(a,cursor))covered+=b-Math.max(a,cursor);
                cursor=Math.max(cursor,b);
            }
            boolean complete=!gaps&&cursor>=w.end().toEpochMilli()-750;
            // Allow closed-tail indexing after the post-roll period. No success is inferred from action intent alone.
            String state=unavailable>0?"UNAVAILABLE":complete?"READY":Instant.now().isBefore(w.end().plusSeconds(20))?"PENDING":segments.isEmpty()?"MISSING":"PARTIAL";
            Map<String,Object> result=new LinkedHashMap<>();result.put("state",state);result.put("start",w.start());result.put("end",w.end());result.put("expiresAt",w.expiresAt());
            result.put("unavailableSegments",unavailable);result.put("coveredSeconds",covered/1000.0);result.put("segments",segments.stream().map(RecordingService.Segment::view).toList());return result;
        }).subscribeOn(Schedulers.boundedElastic());
    }
}
