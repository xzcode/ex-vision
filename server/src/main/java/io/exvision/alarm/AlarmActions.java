package io.exvision.alarm;

import io.exvision.camera.Camera;
import io.exvision.camera.CameraService;
import io.exvision.common.ApiException;
import java.time.Instant;
import java.time.Duration;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Durable action intent. Network delivery and media work run outside the alarm transaction. */
@Service
public class AlarmActions {
    public record Settings(String cameraId, boolean recording, int preSeconds, int postSeconds, boolean notifyWebhook) {}
    public record Window(String alarmId, String cameraId, Instant start, Instant end, Instant expiresAt) {}
    private final JdbcTemplate db;
    private final CameraService cameras;
    private final boolean serverRecordingEnabled;
    public AlarmActions(JdbcTemplate db, CameraService cameras, @Value("${VISION_SERVER_RECORDING_ENABLED:false}") boolean serverRecordingEnabled) {
        this.db=db; this.cameras=cameras; this.serverRecordingEnabled=serverRecordingEnabled;
    }

    public Settings get(String cameraId) {
        cameras.get(cameraId);
        return stored(cameraId);
    }
    public Settings stored(String cameraId) {
        return db.query("SELECT * FROM vision_alarm_action WHERE camera_id=?", (r,n)->new Settings(r.getString("camera_id"),r.getBoolean("recording"),r.getInt("pre_seconds"),r.getInt("post_seconds"),r.getBoolean("notify_webhook")),cameraId)
            .stream().findFirst().orElse(new Settings(cameraId,false,10,20,false));
    }
    @Transactional
    public Settings save(String id, Settings input) {
        Camera camera=cameras.get(id);
        if(input==null || input.preSeconds<0 || input.preSeconds>300 || input.postSeconds<1 || input.postSeconds>600)
            throw ApiException.badRequest("Event recording accepts 0–300 seconds before and 1–600 seconds after an alarm.");
        if(input.recording && !camera.enabled()) throw ApiException.badRequest("Enable the camera before enabling event recording.");
        if(db.update("UPDATE vision_alarm_action SET recording=?,pre_seconds=?,post_seconds=?,notify_webhook=? WHERE camera_id=?",input.recording,input.preSeconds,input.postSeconds,input.notifyWebhook,id)==0)
            db.update("INSERT INTO vision_alarm_action(camera_id,recording,pre_seconds,post_seconds,notify_webhook) VALUES(?,?,?,?,?)",id,input.recording,input.preSeconds,input.postSeconds,input.notifyWebhook);
        return stored(id);
    }
    public Set<String> bufferedCameras() {
        if (!serverRecordingEnabled) return Set.of();
        Set<String> result=new HashSet<>(db.query("SELECT camera_id FROM vision_alarm_action WHERE recording=TRUE",(r,n)->r.getString(1)));
        result.addAll(db.query("SELECT DISTINCT camera_id FROM vision_alarm_capture WHERE end_ms>=?",(r,n)->r.getString(1),System.currentTimeMillis()));
        return result;
    }
    /** Called inside the same transaction that inserts the alarm. Uses ingestion time, not a device's clock. */
    public void enqueue(AlarmService.Alarm alarm, Camera camera) {
        Settings action=stored(camera.id());
        if(serverRecordingEnabled && action.recording) {
            long now=alarm.receivedAt().toEpochMilli();
            db.update("INSERT INTO vision_alarm_capture(alarm_id,camera_id,start_ms,end_ms,expires_at) VALUES(?,?,?,?,?)",
                alarm.id(),camera.id(),now-action.preSeconds*1000L,now+action.postSeconds*1000L,now+Duration.ofDays(camera.retentionDays()).toMillis());
        }
        if(action.notifyWebhook) {
            List<String> revision=db.query("SELECT revision FROM vision_webhook WHERE singleton_id=1 AND enabled=TRUE",(r,n)->r.getString(1));
            if(!revision.isEmpty())db.update("INSERT INTO vision_delivery(alarm_id,revision,status,attempts,next_attempt,updated_at,message) VALUES(?,?,'QUEUED',0,?,?,?)",
                alarm.id(),revision.getFirst(),alarm.receivedAt().toEpochMilli(),alarm.receivedAt().toEpochMilli(),"Waiting for delivery");
        }
    }
    public Optional<Window> window(String alarmId) {
        return db.query("SELECT * FROM vision_alarm_capture WHERE alarm_id=?",(r,n)->new Window(r.getString("alarm_id"),r.getString("camera_id"),Instant.ofEpochMilli(r.getLong("start_ms")),Instant.ofEpochMilli(r.getLong("end_ms")),Instant.ofEpochMilli(r.getLong("expires_at"))),alarmId).stream().findFirst();
    }
    public boolean protectedBuffer(String cameraId, long start, long end, long now) {
        Integer found=db.queryForObject("SELECT COUNT(*) FROM vision_alarm_capture WHERE camera_id=? AND start_ms<? AND end_ms>? AND expires_at>?",Integer.class,cameraId,end,start,now);
        return found!=null && found>0;
    }
    public Map<String,Integer> preBuffers() {
        Map<String,Integer> values=new HashMap<>();
        db.query("SELECT camera_id,pre_seconds FROM vision_alarm_action WHERE recording=TRUE",r->{values.put(r.getString(1),r.getInt(2));});
        return values;
    }
}
