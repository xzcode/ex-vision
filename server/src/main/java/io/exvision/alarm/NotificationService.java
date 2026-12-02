package io.exvision.alarm;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.exvision.common.ApiException;
import io.exvision.common.NetworkTargets;
import io.exvision.common.SecretStore;
import jakarta.annotation.PreDestroy;
import java.io.InputStream;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** At-least-once signed webhooks. A persistent outbox survives a process restart. */
@Service
public class NotificationService {
    public record Input(boolean enabled,String url,String secret) {}
    public record Configuration(boolean enabled,String origin,boolean hasUrl,boolean hasSecret) {}
    public record Delivery(String alarmId,String status,int attempts,Instant updatedAt,String message) {}
    private final JdbcTemplate db; private final SecretStore secrets; private final ObjectMapper json;
    private final HttpClient http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).followRedirects(HttpClient.Redirect.NEVER).build();
    private final ExecutorService workers=new ThreadPoolExecutor(2,2,0,TimeUnit.SECONDS,new SynchronousQueue<>(),r->{Thread t=new Thread(r,"vision-webhook");t.setDaemon(true);return t;});
    private final Set<String> running=ConcurrentHashMap.newKeySet();
    public NotificationService(JdbcTemplate db,SecretStore secrets,ObjectMapper json) {
        this.db=db;this.secrets=secrets;this.json=json;
        db.update("UPDATE vision_delivery SET status='QUEUED',message='Recovered after restart' WHERE status='SENDING'");
    }
    public Configuration config() {
        var rows=db.queryForList("SELECT * FROM vision_webhook WHERE singleton_id=1");
        if(rows.isEmpty())return new Configuration(false,"",false,false);
        var row=rows.getFirst();String endpoint=secrets.decrypt(String.valueOf(row.get("url_cipher")));
        URI uri=endpoint.isBlank()?null:URI.create(endpoint);
        return new Configuration(Boolean.TRUE.equals(row.get("enabled")),uri==null?"":uri.getScheme()+"://"+uri.getRawAuthority(),!endpoint.isBlank(),!String.valueOf(row.get("secret_cipher")).isBlank());
    }
    @Transactional
    public Configuration configure(Input input) {
        if(input==null)throw ApiException.badRequest("Webhook settings are required.");
        var old=db.queryForList("SELECT * FROM vision_webhook WHERE singleton_id=1");
        String url=input.url==null?"":input.url.trim(),secret=input.secret==null?"":input.secret;
        String urlCipher=old.isEmpty()?"":String.valueOf(old.getFirst().get("url_cipher"));
        String secretCipher=old.isEmpty()?"":String.valueOf(old.getFirst().get("secret_cipher"));
        if(!url.isBlank()){validate(url);urlCipher=secrets.encrypt(url);}
        if(!secret.isBlank()) {
            if(secret.length()<32||secret.length()>1024||secret.chars().anyMatch(c->c<32))throw ApiException.badRequest("The webhook signing secret must contain 32–1024 printable characters.");
            secretCipher=secrets.encrypt(secret);
        }
        if(input.enabled && (urlCipher.isBlank()||secretCipher.isBlank()))throw ApiException.badRequest("A webhook URL and signing secret are required before enabling delivery.");
        if(input.enabled)validate(secrets.decrypt(urlCipher));
        String revision=UUID.randomUUID().toString();
        if(db.update("UPDATE vision_webhook SET enabled=?,url_cipher=?,secret_cipher=?,revision=? WHERE singleton_id=1",input.enabled,urlCipher,secretCipher,revision)==0)
            db.update("INSERT INTO vision_webhook(singleton_id,enabled,url_cipher,secret_cipher,revision) VALUES(1,?,?,?,?)",input.enabled,urlCipher,secretCipher,revision);
        db.update("UPDATE vision_delivery SET status='CANCELLED',message='Destination settings changed',updated_at=? WHERE status='QUEUED'",System.currentTimeMillis());
        return config();
    }
    static URI validate(String endpoint) {
        URI uri=NetworkTargets.http(endpoint);
        // Plain HTTP is permitted only for explicitly configured local receivers.
        if(uri.getScheme().equalsIgnoreCase("http"))try{
            for(InetAddress address:InetAddress.getAllByName(uri.getHost()))
                if(!address.isLoopbackAddress()&&!address.isSiteLocalAddress())throw ApiException.badRequest("Public webhook receivers require HTTPS.");
        }catch(java.net.UnknownHostException e){throw ApiException.badRequest("Webhook host could not be resolved.");}
        return uri;
    }
    public List<Delivery> history() {
        return db.query("SELECT * FROM vision_delivery ORDER BY updated_at DESC LIMIT 100",(r,n)->new Delivery(r.getString("alarm_id"),r.getString("status"),r.getInt("attempts"),Instant.ofEpochMilli(r.getLong("updated_at")),r.getString("message")));
    }
    @Scheduled(fixedDelay=1500,initialDelay=3000)
    public void dispatch() {
        long staleBefore=System.currentTimeMillis()-30000;
        for(String id:db.query("SELECT alarm_id FROM vision_delivery WHERE status='SENDING' AND updated_at<?",(r,n)->r.getString(1),staleBefore))
            if(!running.contains(id))db.update("UPDATE vision_delivery SET status='QUEUED',next_attempt=?,message='Recovered stalled delivery' WHERE alarm_id=? AND status='SENDING' AND updated_at<?",System.currentTimeMillis(),id,staleBefore);
        for(String id:db.query("SELECT alarm_id FROM vision_delivery WHERE status='QUEUED' AND next_attempt<=? ORDER BY next_attempt LIMIT 16",(r,n)->r.getString(1),System.currentTimeMillis())) {
            if(!running.add(id))continue;
            try{workers.execute(()->{try{deliver(id);}finally{running.remove(id);}});}catch(RejectedExecutionException full){running.remove(id);break;}
        }
    }
    void deliver(String id) {
        long now=System.currentTimeMillis();
        if(db.update("UPDATE vision_delivery SET status='SENDING',attempts=attempts+1,updated_at=? WHERE alarm_id=? AND status='QUEUED' AND next_attempt<=?",now,id,now)!=1)return;
        int attempts=1;
        try {
            attempts=db.queryForObject("SELECT attempts FROM vision_delivery WHERE alarm_id=?",Integer.class,id);
            if(attempts>6){finish(id,"FAILED","Delivery attempt limit reached",now);return;}
            var configs=db.queryForList("SELECT w.url_cipher,w.secret_cipher FROM vision_webhook w JOIN vision_delivery d ON d.revision=w.revision WHERE w.singleton_id=1 AND w.enabled=TRUE AND d.alarm_id=?",id);
            if(configs.isEmpty()){finish(id,"CANCELLED","Destination disabled or changed",now);return;}
            var cfg=configs.getFirst();URI uri=validate(secrets.decrypt(String.valueOf(cfg.get("url_cipher"))));
            var alarms=db.queryForList("SELECT id,camera_id,camera_name,kind,topic,event_at,received_at FROM vision_alarm WHERE id=?",id);
            if(alarms.isEmpty()){finish(id,"FAILED","Alarm is unavailable",now);return;}
            var alarm=alarms.getFirst();Map<String,Object> payload=new LinkedHashMap<>();
            payload.put("version",1);payload.put("id",id);payload.put("cameraId",alarm.get("camera_id"));payload.put("cameraName",alarm.get("camera_name"));payload.put("kind",alarm.get("kind"));payload.put("topic",alarm.get("topic"));
            payload.put("eventAt",Instant.ofEpochMilli(((Number)alarm.get("event_at")).longValue()).toString());payload.put("receivedAt",Instant.ofEpochMilli(((Number)alarm.get("received_at")).longValue()).toString());
            String body=json.writeValueAsString(payload),timestamp=Long.toString(Instant.now().getEpochSecond());
            HttpRequest request=HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(5)).header("Content-Type","application/json")
                .header("X-EX-Vision-Id",id).header("X-EX-Vision-Timestamp",timestamp)
                .header("X-EX-Vision-Signature","sha256="+signature(secrets.decrypt(String.valueOf(cfg.get("secret_cipher"))),timestamp,body))
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
            HttpResponse<InputStream> reply=http.send(request,HttpResponse.BodyHandlers.ofInputStream());
            try(InputStream ignored=reply.body()) {
                int status=reply.statusCode();
                if(status>=200&&status<300){finish(id,"DELIVERED","Receiver accepted the event",System.currentTimeMillis());return;}
                if(status!=429&&status<500){finish(id,"FAILED","Receiver rejected delivery (HTTP "+status+")",System.currentTimeMillis());return;}
            }
            retry(id,attempts,"Receiver temporarily unavailable");
        }catch(InterruptedException interrupted){Thread.currentThread().interrupt();retry(id,attempts,"Delivery interrupted");}
        catch(Exception ignored){retry(id,attempts,"Delivery failed; verify receiver, network and trust configuration");}
    }
    static String signature(String secret,String timestamp,String body)throws Exception {
        Mac mac=Mac.getInstance("HmacSHA256");mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8),"HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal((timestamp+"."+body).getBytes(StandardCharsets.UTF_8)));
    }
    private void retry(String id,int attempts,String message) {
        long now=System.currentTimeMillis();
        if(attempts>=6)finish(id,"FAILED",message,now);
        else db.update("UPDATE vision_delivery SET status='QUEUED',next_attempt=?,updated_at=?,message=? WHERE alarm_id=?",now+(1L<<attempts)*1000,now,message,id);
    }
    private void finish(String id,String status,String message,long now){db.update("UPDATE vision_delivery SET status=?,updated_at=?,message=? WHERE alarm_id=?",status,now,message,id);}
    @PreDestroy public void close(){workers.shutdownNow();}
}
