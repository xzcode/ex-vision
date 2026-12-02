package io.exvision.ai;

import io.exvision.alarm.AlarmService;
import io.exvision.camera.Camera;
import io.exvision.camera.CameraService;
import io.exvision.common.ApiException;
import jakarta.annotation.PreDestroy;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class AiService {
    public record Rule(String id,String cameraId,String name,boolean enabled,String label,double confidence,
                       double x1,double y1,double x2,double y2,int minimumObjects,int dwellSeconds,int cooldownSeconds,
                       int sampleSeconds,Instant lastFiredAt,Instant updatedAt){}
    public record Hit(String id,String ruleId,String ruleName,String cameraId,String cameraName,String label,double confidence,
                      double x1,double y1,double x2,double y2,int objectCount,Instant detectedAt,String alarmId){}
    public record CameraHealth(String cameraId,String state,Instant sampledAt,int objects,long inferenceMillis){}
    public record Status(OnnxDetector.Status detector,List<CameraHealth> cameras,int activeWorkers,int workerCapacity){}
    private final JdbcTemplate db;private final CameraService cameras;private final AlarmService alarms;
    private final OnnxDetector detector;private final AiFrameSource frames;private final AiSettings settings;
    private final TransactionTemplate transaction;
    private final ThreadPoolExecutor workers=new ThreadPoolExecutor(2,2,30,TimeUnit.SECONDS,new SynchronousQueue<>(),Thread.ofPlatform().daemon(true).name("vision-ai-",0).factory(),new ThreadPoolExecutor.AbortPolicy());
    private final Set<String> busy=ConcurrentHashMap.newKeySet();
    private final Map<String,Long> nextAt=new ConcurrentHashMap<>();
    private final Map<String,AiRuleEvaluator.Observation> observations=new ConcurrentHashMap<>();
    private final Map<String,CameraHealth> health=new ConcurrentHashMap<>();
    private final AtomicInteger cursor=new AtomicInteger();
    public AiService(JdbcTemplate db,CameraService cameras,AlarmService alarms,OnnxDetector detector,AiFrameSource frames,AiSettings settings,PlatformTransactionManager transactions){
        this.db=db;this.cameras=cameras;this.alarms=alarms;this.detector=detector;this.frames=frames;this.settings=settings;transaction=new TransactionTemplate(transactions);
    }
    public Status status(){return new Status(detector.status(),health.values().stream().sorted(Comparator.comparing(CameraHealth::cameraId)).toList(),workers.getActiveCount(),2);}
    public List<Rule> rules(String cameraId){
        if(cameraId!=null&&!cameraId.isBlank()){cameras.get(cameraId);return db.query("SELECT * FROM vision_ai_rule WHERE camera_id=? ORDER BY name,id",(r,n)->mapRule(r),cameraId);}
        return db.query("SELECT r.* FROM vision_ai_rule r JOIN vision_camera c ON r.camera_id=c.id ORDER BY r.camera_id,r.name,r.id",(r,n)->mapRule(r));
    }
    public Rule save(String id,Rule value){
        if(value==null)throw ApiException.badRequest("An AI rule is required.");
        Camera camera=cameras.get(value.cameraId());validate(value);
        if(value.enabled&&!camera.enabled())throw ApiException.badRequest("Enable the camera before enabling AI rules.");
        if(value.enabled&&detector.status().ready()&&!detector.status().labels().contains(value.label()))throw ApiException.badRequest("This label is not present in the configured model.");
        String key=id==null?UUID.randomUUID().toString():id;Instant updated=Instant.now();
        if(id==null)db.update("INSERT INTO vision_ai_rule(id,camera_id,name,enabled,label,confidence,region_x1,region_y1,region_x2,region_y2,minimum_objects,dwell_seconds,cooldown_seconds,sample_seconds,updated_at) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
            key,value.cameraId,value.name.trim(),value.enabled,value.label.trim(),value.confidence,value.x1,value.y1,value.x2,value.y2,value.minimumObjects,value.dwellSeconds,value.cooldownSeconds,value.sampleSeconds,updated.toString());
        else if(db.update("UPDATE vision_ai_rule SET camera_id=?,name=?,enabled=?,label=?,confidence=?,region_x1=?,region_y1=?,region_x2=?,region_y2=?,minimum_objects=?,dwell_seconds=?,cooldown_seconds=?,sample_seconds=?,updated_at=? WHERE id=?",
            value.cameraId,value.name.trim(),value.enabled,value.label.trim(),value.confidence,value.x1,value.y1,value.x2,value.y2,value.minimumObjects,value.dwellSeconds,value.cooldownSeconds,value.sampleSeconds,updated.toString(),key)==0)throw ApiException.notFound("AI rule not found.");
        observations.remove(key);nextAt.remove(camera.id());
        return db.query("SELECT * FROM vision_ai_rule WHERE id=?",(r,n)->mapRule(r),key).getFirst();
    }
    public void delete(String id){if(db.update("DELETE FROM vision_ai_rule WHERE id=?",id)==0)throw ApiException.notFound("AI rule not found.");observations.remove(id);}
    static void validate(Rule r){
        if(r.name==null||r.name.isBlank()||r.name.trim().length()>160||r.name.chars().anyMatch(c->c<32)
            ||r.label==null||r.label.isBlank()||r.label.trim().length()>80||r.label.chars().anyMatch(c->c<32))throw ApiException.badRequest("AI rule name and label are required.");
        if(!Double.isFinite(r.confidence)||r.confidence<0.05||r.confidence>1||!Double.isFinite(r.x1)||!Double.isFinite(r.y1)||!Double.isFinite(r.x2)||!Double.isFinite(r.y2)
            ||r.x1<0||r.y1<0||r.x2>1||r.y2>1||r.x1>=r.x2||r.y1>=r.y2)throw ApiException.badRequest("Confidence must be 0.05–1 and the detection region must be a valid normalized rectangle.");
        if(r.minimumObjects<1||r.minimumObjects>100||r.dwellSeconds<0||r.dwellSeconds>3600||r.cooldownSeconds<1||r.cooldownSeconds>86400||r.sampleSeconds<2||r.sampleSeconds>60)
            throw ApiException.badRequest("Invalid AI occupancy, cooldown or sampling interval.");
    }
    public List<Hit> detections(String cameraId,int limit,int offset){
        if(limit<1||limit>200||offset<0)throw ApiException.badRequest("Invalid detection page.");
        if(cameraId!=null&&!cameraId.isBlank())return db.query("SELECT * FROM vision_ai_detection WHERE camera_id=? ORDER BY detected_at DESC,id DESC LIMIT ? OFFSET ?",(r,n)->mapHit(r),cameraId,limit,offset);
        return db.query("SELECT * FROM vision_ai_detection ORDER BY detected_at DESC,id DESC LIMIT ? OFFSET ?",(r,n)->mapHit(r),limit,offset);
    }
    @Scheduled(fixedDelay=1000,initialDelay=5000)
    public void sample(){
        if(!detector.status().ready())return;
        List<Rule> active=rules(null).stream().filter(Rule::enabled).toList();
        Set<String> activeRules=new HashSet<>();Map<String,List<Rule>> byCamera=new LinkedHashMap<>();
        for(Rule rule:active){activeRules.add(rule.id);byCamera.computeIfAbsent(rule.cameraId,k->new ArrayList<>()).add(rule);}
        observations.keySet().retainAll(activeRules);health.keySet().retainAll(byCamera.keySet());nextAt.keySet().retainAll(byCamera.keySet());
        List<String> ids=new ArrayList<>(byCamera.keySet());if(ids.isEmpty())return;
        int start=Math.floorMod(cursor.getAndIncrement(),ids.size());long now=System.nanoTime()/1000000L;
        for(int index=0;index<ids.size();index++){
            String id=ids.get((start+index)%ids.size());if(now<nextAt.getOrDefault(id,0L)||!busy.add(id))continue;
            List<Rule> selected=List.copyOf(byCamera.get(id));
            try{workers.execute(()->process(id,selected));}
            catch(RejectedExecutionException saturated){busy.remove(id);break;}
        }
    }
    private void process(String id,List<Rule> selected){
        try{
            Camera camera=cameras.get(id);if(!camera.enabled()){reset(selected);health.put(id,new CameraHealth(id,"CAMERA_DISABLED",null,0,0));return;}
            long started=System.nanoTime();var frame=frames.capture(camera);List<Detection> objects=detector.detect(frame);
            Camera current=cameras.get(id);if(!current.enabled()||!current.updatedAt().equals(camera.updatedAt())){reset(selected);return;}
            Instant time=Instant.now();long mono=System.nanoTime()/1000000L;
            evaluate(camera,selected,objects,time,mono);
            health.put(id,new CameraHealth(id,"ACTIVE",time,objects.size(),(System.nanoTime()-started)/1000000L));
        }catch(Exception e){reset(selected);health.put(id,new CameraHealth(id,"FRAME_OR_INFERENCE_UNAVAILABLE",Instant.now(),0,0));}
        finally{nextAt.put(id,System.nanoTime()/1000000L+selected.stream().mapToInt(Rule::sampleSeconds).min().orElse(5)*1000L);busy.remove(id);}
    }
    void evaluate(Camera camera,List<Rule> rules,List<Detection> objects,Instant time,long monotonic){
        for(Rule rule:rules){
            var match=AiRuleEvaluator.evaluate(rule,camera.updatedAt().toString(),objects,observations.get(rule.id),monotonic);
            if(match.observation()==null)observations.remove(rule.id);else observations.put(rule.id,match.observation());
            if(!match.satisfied())continue;
            Detection best=match.matches().stream().max(Comparator.comparingDouble(Detection::confidence)).orElseThrow();
            transaction.executeWithoutResult(status->{
                int claimed=db.update("UPDATE vision_ai_rule SET last_fired_at=? WHERE id=? AND enabled=TRUE AND updated_at=? AND (last_fired_at IS NULL OR last_fired_at<=?)",
                    time.toEpochMilli(),rule.id,rule.updatedAt.toString(),time.toEpochMilli()-rule.cooldownSeconds*1000L);
                if(claimed==0)return;
                var alarm=alarms.recordAi(camera,rule.id,rule.name,time);
                if(alarm==null){status.setRollbackOnly();return;}
                db.update("INSERT INTO vision_ai_detection(id,rule_id,rule_name,camera_id,camera_name,label,confidence,box_x1,box_y1,box_x2,box_y2,object_count,detected_at,alarm_id) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    UUID.randomUUID().toString(),rule.id,rule.name,camera.id(),camera.name(),best.label(),best.confidence(),best.x1(),best.y1(),best.x2(),best.y2(),match.matches().size(),time.toEpochMilli(),alarm.id());
            });
        }
    }
    private void reset(List<Rule> rules){rules.forEach(r->observations.remove(r.id));}
    @Scheduled(fixedDelay=3600000,initialDelay=60000)
    public void cleanup(){db.update("DELETE FROM vision_ai_detection WHERE detected_at<?",System.currentTimeMillis()-settings.retentionDays*86400000L);}
    @PreDestroy public void close(){workers.shutdownNow();observations.clear();}
    private static Rule mapRule(ResultSet r)throws SQLException{Long fired=r.getObject("last_fired_at",Long.class);return new Rule(r.getString("id"),r.getString("camera_id"),r.getString("name"),r.getBoolean("enabled"),r.getString("label"),r.getDouble("confidence"),r.getDouble("region_x1"),r.getDouble("region_y1"),r.getDouble("region_x2"),r.getDouble("region_y2"),r.getInt("minimum_objects"),r.getInt("dwell_seconds"),r.getInt("cooldown_seconds"),r.getInt("sample_seconds"),fired==null?null:Instant.ofEpochMilli(fired),Instant.parse(r.getString("updated_at")));}
    private static Hit mapHit(ResultSet r)throws SQLException{return new Hit(r.getString("id"),r.getString("rule_id"),r.getString("rule_name"),r.getString("camera_id"),r.getString("camera_name"),r.getString("label"),r.getDouble("confidence"),r.getDouble("box_x1"),r.getDouble("box_y1"),r.getDouble("box_x2"),r.getDouble("box_y2"),r.getInt("object_count"),Instant.ofEpochMilli(r.getLong("detected_at")),r.getString("alarm_id"));}
}
