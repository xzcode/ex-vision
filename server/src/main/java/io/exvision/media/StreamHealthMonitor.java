package io.exvision.media;
import io.exvision.alarm.AlarmService;

import io.exvision.camera.Camera;
import io.exvision.camera.CameraService;
import java.time.Instant;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** Monitor only explicitly persistent main paths, not sleeping on-demand streams. */
@Service
public class StreamHealthMonitor {
    private final CameraService cameras;
    private final MediaService media;
    private final AlarmService alarms;
    private final long thresholdMillis;
    private final Map<String,State> states=new HashMap<>();
    record State(Instant revision, Boolean observed, long since, Boolean confirmed) {}
    record Result(State state, String alarm) {}
    public StreamHealthMonitor(CameraService cameras,MediaService media,AlarmService alarms,
        @Value("${VISION_STREAM_ALARM_SECONDS:15}") long seconds){
        this.cameras=cameras;this.media=media;this.alarms=alarms;
        if(seconds<3||seconds>600)throw new IllegalArgumentException("Stream alarm threshold must be 3–600 seconds");
        this.thresholdMillis=seconds*1000;
    }
    static Result advance(State before,Instant revision,Boolean ready,long now,long threshold){
        if(before==null||!revision.equals(before.revision))before=new State(revision,null,now,null);
        // An unavailable media engine suspends measurement, preserves the last confirmed state.
        if(ready==null)return new Result(new State(revision,null,now,before.confirmed),null);
        long since=Objects.equals(before.observed,ready)?before.since:now;
        Boolean confirmed=before.confirmed;String alarm=null;
        if(now-since>=threshold&&!Objects.equals(confirmed,ready)){
            if(!ready)alarm="STREAM_LOST";
            else if(Boolean.FALSE.equals(confirmed))alarm="STREAM_RECOVERED";
            confirmed=ready;
        }
        return new Result(new State(revision,ready,since,confirmed),alarm);
    }
    @Scheduled(fixedDelayString="${VISION_STREAM_ALARM_POLL_MS:3000}",initialDelay=4000)
    public synchronized void poll(){
        Set<String> ids=alarms.monitoredStreams();Set<String> active=new HashSet<>();
        long now=System.nanoTime()/1_000_000L;
        for(Camera camera:cameras.list()){
            if(!camera.enabled()||!ids.contains(camera.id()))continue;
            active.add(camera.id());
            Result result=advance(states.get(camera.id()),camera.updatedAt(),media.monitoredStreamReady(camera.id()),now,thresholdMillis);
            states.put(camera.id(),result.state);
            if(result.alarm!=null)alarms.record(camera,result.alarm,
                result.alarm.equals("STREAM_LOST")?"Main RTSP stream is not ready":"Main RTSP stream is ready again",Instant.now());
        }
        states.keySet().retainAll(active);
    }
}
