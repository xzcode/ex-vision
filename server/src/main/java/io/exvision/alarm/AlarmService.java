package io.exvision.alarm;

import io.exvision.camera.Camera;
import io.exvision.camera.CameraService;
import io.exvision.common.ApiException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AlarmService {
    public record Rule(String cameraId,boolean enabled,boolean motion,boolean tamper,boolean connection,int cooldownSeconds) {}
    public record Alarm(String id,String cameraId,String cameraName,String kind,String topic,Instant eventAt,Instant receivedAt,Instant acknowledgedAt) {}
    private final JdbcTemplate jdbc;
    private final CameraService cameras;
    private final AlarmActions actions;
    private final Object[] locks=new Object[64];
    public AlarmService(JdbcTemplate jdbc, CameraService cameras, AlarmActions actions){this.jdbc=jdbc;this.cameras=cameras;this.actions=actions;Arrays.setAll(locks,i->new Object());}
    public Rule getRule(String id){
        cameras.get(id);
        return jdbc.query("SELECT * FROM vision_alarm_rule WHERE camera_id=?", (rs,n)->rule(rs),id).stream().findFirst().orElse(new Rule(id,false,true,true,true,30));
    }
    public List<Rule> enabledRules(){return jdbc.query("SELECT * FROM vision_alarm_rule WHERE enabled=TRUE ORDER BY camera_id",(rs,n)->rule(rs));}
    public Set<String> monitoredStreams(){
        return new HashSet<>(jdbc.query("SELECT camera_id FROM vision_alarm_rule WHERE enabled=TRUE AND connection=TRUE",(rs,n)->rs.getString(1)));
    }
    private static Rule rule(ResultSet rs)throws SQLException{return new Rule(rs.getString("camera_id"),rs.getBoolean("enabled"),rs.getBoolean("motion"),rs.getBoolean("tamper"),rs.getBoolean("connection"),rs.getInt("cooldown_seconds"));}
    @Transactional
    public Rule saveRule(String id,Rule r){
        Camera c=cameras.get(id);
        if(r==null||r.cooldownSeconds<0||r.cooldownSeconds>3600)throw ApiException.badRequest("Alarm cooldown must be between 0 and 3600 seconds.");
        if(r.enabled&&!c.enabled())throw ApiException.badRequest("Enable this camera before enabling alarms.");
        if(r.enabled&&(r.motion||r.tamper)&&c.onvifUrl().isBlank())throw ApiException.badRequest("Motion and tamper events require an ONVIF URL. Stream alarms can work with RTSP alone.");
        int count=jdbc.update("UPDATE vision_alarm_rule SET enabled=?,motion=?,tamper=?,connection=?,cooldown_seconds=? WHERE camera_id=?",r.enabled,r.motion,r.tamper,r.connection,r.cooldownSeconds,id);
        if(count==0)jdbc.update("INSERT INTO vision_alarm_rule(camera_id,enabled,motion,tamper,connection,cooldown_seconds) VALUES(?,?,?,?,?,?)",id,r.enabled,r.motion,r.tamper,r.connection,r.cooldownSeconds);
        return getRule(id);
    }
    @Transactional
    public void record(Camera c,String kind,String topic,Instant eventAt){
        synchronized(locks[Math.floorMod(c.id().hashCode(),locks.length)]){
            jdbc.query("SELECT id FROM vision_camera WHERE id=? FOR UPDATE",(rs,n)->rs.getString(1),c.id());
            Rule r;
            try{r=getRule(c.id());}catch(ApiException deleted){return;}
            if(!r.enabled||!switch(kind){case "MOTION"->r.motion;case "TAMPER"->r.tamper;case "EVENT_UNREACHABLE","EVENT_RECOVERED","STREAM_LOST","STREAM_RECOVERED"->r.connection;default->false;})return;
            long now=System.currentTimeMillis();
            Long recent=jdbc.queryForObject("SELECT MAX(received_at) FROM vision_alarm WHERE camera_id=? AND kind=?",Long.class,c.id(),kind);
            if(recent!=null&&now-recent<r.cooldownSeconds*1000L)return;
            insert(c,kind,topic,eventAt,now);
        }
    }
    @Transactional
    public Alarm recordAi(Camera c,String ruleId,String ruleName,Instant eventAt){
        Camera current=cameras.get(c.id());
        if(!current.enabled())throw ApiException.badRequest("The camera is disabled.");
        return insert(current,"AI_DETECTION",ruleName+" ["+ruleId+"]",eventAt,System.currentTimeMillis());
    }
    private Alarm insert(Camera c,String kind,String topic,Instant eventAt,long now){
            String safe=topic==null?"":topic.replaceAll("[\\p{Cntrl}]"," ");
            if(safe.length()>512)safe=safe.substring(0,512);
            // Reject wildly incorrect device timestamps; retain the actual ingestion time separately.
            Instant occurred=eventAt==null?Instant.ofEpochMilli(now):eventAt;
            if(occurred.isBefore(Instant.parse("2000-01-01T00:00:00Z"))||occurred.isAfter(Instant.ofEpochMilli(now+86400000L)))occurred=Instant.ofEpochMilli(now);
            Alarm alarm=new Alarm(UUID.randomUUID().toString(),c.id(),c.name(),kind,safe,occurred,Instant.ofEpochMilli(now),null);
            jdbc.update("INSERT INTO vision_alarm(id,camera_id,camera_name,kind,topic,event_at,received_at) VALUES(?,?,?,?,?,?,?)",
                alarm.id(),c.id(),c.name(),kind,safe,occurred.toEpochMilli(),now);
            actions.enqueue(alarm,c);
            return alarm;
    }
    public Alarm get(String id){return jdbc.query("SELECT * FROM vision_alarm WHERE id=?",(rs,n)->map(rs),id).stream().findFirst().orElseThrow(()->ApiException.notFound("Alarm not found."));}
    public List<Alarm> list(String cameraId,boolean unacknowledged,int limit,int offset){
        if(limit<1||limit>200||offset<0)throw ApiException.badRequest("Invalid alarm page.");
        StringBuilder sql=new StringBuilder("SELECT * FROM vision_alarm WHERE 1=1");List<Object> args=new ArrayList<>();
        if(cameraId!=null&&!cameraId.isBlank()){sql.append(" AND camera_id=?");args.add(cameraId);}
        if(unacknowledged)sql.append(" AND acknowledged_at IS NULL");
        sql.append(" ORDER BY received_at DESC,id DESC LIMIT ? OFFSET ?");args.add(limit);args.add(offset);
        return jdbc.query(sql.toString(),(rs,n)->map(rs),args.toArray());
    }
    private static Alarm map(ResultSet rs)throws SQLException{
        Long ack=rs.getObject("acknowledged_at",Long.class);
        return new Alarm(rs.getString("id"),rs.getString("camera_id"),rs.getString("camera_name"),rs.getString("kind"),rs.getString("topic"),
            Instant.ofEpochMilli(rs.getLong("event_at")),Instant.ofEpochMilli(rs.getLong("received_at")),ack==null?null:Instant.ofEpochMilli(ack));
    }
    public Alarm acknowledge(String id){
        jdbc.update("UPDATE vision_alarm SET acknowledged_at=? WHERE id=? AND acknowledged_at IS NULL",System.currentTimeMillis(),id);
        return jdbc.query("SELECT * FROM vision_alarm WHERE id=?",(rs,n)->map(rs),id).stream().findFirst().orElseThrow(()->ApiException.notFound("Alarm not found."));
    }
}
