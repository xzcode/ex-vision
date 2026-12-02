package io.exvision.gb28181;

import io.exvision.common.ApiException;
import io.exvision.common.SecretStore;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class GbRepository {
    private final JdbcTemplate jdbc; private final SecretStore secrets;
    public GbRepository(JdbcTemplate jdbc,SecretStore secrets){this.jdbc=jdbc;this.secrets=secrets;}
    public record Device(String deviceId,String name,boolean enabled,String timezone,boolean hasPassword){}
    public record Provision(String deviceId,String name,String password,Boolean enabled,String timezone){}
    public record Channel(String deviceId,String channelId,String name,boolean online,String manufacturer,String cameraId){}
    public List<Device> devices(){return jdbc.query("SELECT * FROM vision_gb_device ORDER BY name,device_id",(r,n)->new Device(r.getString("device_id"),r.getString("name"),r.getBoolean("enabled"),r.getString("timezone"),!r.getString("password_cipher").isEmpty()));}
    public Device get(String id){id(id);return jdbc.query("SELECT * FROM vision_gb_device WHERE device_id=?",(r,n)->new Device(r.getString("device_id"),r.getString("name"),r.getBoolean("enabled"),r.getString("timezone"),!r.getString("password_cipher").isEmpty()),id).stream().findFirst().orElseThrow(()->ApiException.notFound("GB28181 device is not provisioned."));}
    String password(String id){return secrets.decrypt(jdbc.queryForObject("SELECT password_cipher FROM vision_gb_device WHERE device_id=?",String.class,id));}
    @Transactional public Device save(Provision p){
        if(p==null)throw ApiException.badRequest("Device details are required.");id(p.deviceId);
        String name=label(p.name,160),zone=p.timezone==null?"Asia/Shanghai":p.timezone;try{ZoneId.of(zone);}catch(Exception e){throw ApiException.badRequest("Invalid device timezone.");}
        String password=p.password==null?"":p.password;if(password.length()>256||password.chars().anyMatch(c->c<32))throw ApiException.badRequest("Invalid SIP password.");
        List<String> old=jdbc.query("SELECT password_cipher FROM vision_gb_device WHERE device_id=?",(r,n)->r.getString(1),p.deviceId);
        if(old.isEmpty()&&password.length()<12)throw ApiException.badRequest("Use a SIP password of at least 12 characters.");
        if(!password.isEmpty()&&password.length()<12)throw ApiException.badRequest("Use a SIP password of at least 12 characters.");
        String cipher=password.isEmpty()?old.getFirst():secrets.encrypt(password);boolean enabled=p.enabled==null||p.enabled;
        if(old.isEmpty())jdbc.update("INSERT INTO vision_gb_device(device_id,name,password_cipher,enabled,timezone,updated_at) VALUES(?,?,?,?,?,?)",p.deviceId,name,cipher,enabled,zone,Instant.now().toString());
        else jdbc.update("UPDATE vision_gb_device SET name=?,password_cipher=?,enabled=?,timezone=?,updated_at=? WHERE device_id=?",name,cipher,enabled,zone,Instant.now().toString(),p.deviceId);
        return get(p.deviceId);
    }
    @Transactional public void delete(String id){get(id);jdbc.update("DELETE FROM vision_gb_channel WHERE device_id=?",id);jdbc.update("DELETE FROM vision_gb_device WHERE device_id=?",id);}
    public List<Channel> channels(String id){get(id);return jdbc.query("SELECT * FROM vision_gb_channel WHERE device_id=? ORDER BY name,channel_id",(r,n)->new Channel(r.getString("device_id"),r.getString("channel_id"),r.getString("name"),r.getBoolean("online"),r.getString("manufacturer"),r.getString("camera_id")),id);}
    public Channel channel(String device,String channel){id(channel);get(device);return jdbc.query("SELECT * FROM vision_gb_channel WHERE device_id=? AND channel_id=?",(r,n)->new Channel(r.getString("device_id"),r.getString("channel_id"),r.getString("name"),r.getBoolean("online"),r.getString("manufacturer"),r.getString("camera_id")),device,channel).stream().findFirst().orElseThrow(()->ApiException.notFound("Refresh the device catalog before selecting a channel."));}
    public void discovered(String device,String channel,String name,boolean online,String manufacturer){
        id(device);id(channel);name=label(name.isBlank()?channel:name,160);manufacturer=manufacturer.substring(0,Math.min(160,manufacturer.length()));
        int n=jdbc.update("UPDATE vision_gb_channel SET name=?,online=?,manufacturer=?,updated_at=? WHERE device_id=? AND channel_id=?",name,online,manufacturer,Instant.now().toString(),device,channel);
        if(n==0)jdbc.update("INSERT INTO vision_gb_channel(device_id,channel_id,name,online,manufacturer,updated_at) VALUES(?,?,?,?,?,?)",device,channel,name,online,manufacturer,Instant.now().toString());
    }
    @Transactional public void completeCatalog(String device,java.util.Set<String> seen){
        for(Channel channel:channels(device))if(!seen.contains(channel.channelId()))jdbc.update("UPDATE vision_gb_channel SET online=false,updated_at=? WHERE device_id=? AND channel_id=?",Instant.now().toString(),device,channel.channelId());
    }
    public void link(String device,String channel,String camera){jdbc.update("UPDATE vision_gb_channel SET camera_id=? WHERE device_id=? AND channel_id=?",camera,device,channel);}
    void saveSession(GbService.Session session,String bridgeApi){
        try{String payload=new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(session);int changed=jdbc.update("UPDATE vision_gb_session SET bridge_api=?,payload=? WHERE session_id=?",bridgeApi,payload,session.id());if(changed==0)jdbc.update("INSERT INTO vision_gb_session(session_id,bridge_api,payload) VALUES(?,?,?)",session.id(),bridgeApi,payload);}
        catch(java.io.IOException e){throw new IllegalStateException("Cannot save the GB28181 session journal",e);}
    }
    List<GbService.Session> storedSessions(String bridgeApi){return jdbc.query("SELECT payload FROM vision_gb_session WHERE bridge_api=?",(r,n)->{try{return new com.fasterxml.jackson.databind.ObjectMapper().readValue(r.getString(1),GbService.Session.class);}catch(java.io.IOException e){throw new IllegalStateException("Cannot read the GB28181 session journal",e);}},bridgeApi);}
    void forgetSession(String id){jdbc.update("DELETE FROM vision_gb_session WHERE session_id=?",id);}
    static String id(String id){if(id==null||!id.matches("[0-9]{20}"))throw ApiException.badRequest("GB28181 identifiers must contain 20 decimal digits.");return id;}
    static String label(String v,int max){if(v==null||v.isBlank()||v.length()>max||v.chars().anyMatch(c->c<32))throw ApiException.badRequest("Invalid device name.");return v.trim();}
}
