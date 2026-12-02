package io.exvision.talk;

import io.exvision.auth.AuthService;
import io.exvision.camera.Camera;
import io.exvision.camera.CameraService;
import io.exvision.common.ApiException;
import jakarta.annotation.PreDestroy;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** Camera-exclusive, authenticated, short-lived microphone sessions. No audio is persisted. */
@Service
public class TalkService {
    private final CameraService cameras;
    private final AuthService auth;
    private final ConcurrentHashMap<String,Session> sessions=new ConcurrentHashMap<>();
    private final Semaphore resources=new Semaphore(8);
    public TalkService(CameraService cameras,AuthService auth){this.cameras=cameras;this.auth=auth;}
    public record Ticket(String id,String codec,int sampleRate,int frameSamples,int maxSeconds,Instant expiresAt){}
    static final class Session {
        final String id=UUID.randomUUID().toString(),cameraId,owner;
        final Instant revision;
        volatile RtspBackchannel channel;
        volatile long deadline=System.nanoTime()+20_000_000_000L,lastActivity=System.nanoTime();
        long creditAt; double credits=1600;
        Session(Camera camera,String owner){cameraId=camera.id();revision=camera.updatedAt();this.owner=owner;}
    }
    private static String owner(String cookie){
        if(cookie==null||cookie.length()<32||cookie.length()>128)throw new ApiException(HttpStatus.UNAUTHORIZED,"TALK_AUTH_REQUIRED","Sign in before talking.");
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(cookie.getBytes(StandardCharsets.UTF_8)));}
        catch(Exception e){throw new IllegalStateException("Session digest unavailable");}
    }
    public Ticket start(String cameraId,String cookie){
        String owner=owner(cookie);
        Camera camera=cameras.get(cameraId);
        if(!camera.enabled())throw unavailable();
        if(!resources.tryAcquire())throw new ApiException(HttpStatus.TOO_MANY_REQUESTS,"TALK_BUSY","Audio session resources are busy.");
        Session s=new Session(camera,owner);
        if(sessions.putIfAbsent(cameraId,s)!=null){
            resources.release();throw new ApiException(HttpStatus.CONFLICT,"TALK_IN_USE","This camera already has an active talk session.");
        }
        try{
            RtspBackchannel channel=RtspBackchannel.open(camera.rtspUrl(),camera.username(),cameras.onvifPassword(cameraId));
            if(sessions.get(cameraId)!=s||channel.isClosed()){channel.close();throw unavailable();}
            Camera current;
            try{current=cameras.get(cameraId);}catch(RuntimeException e){channel.close();throw e;}
            if(!current.enabled()||!current.updatedAt().equals(s.revision)){channel.close();throw unavailable();}
            try{if(auth.authenticate(cookie).isEmpty())throw unavailable();}catch(RuntimeException e){channel.close();throw e;}
            int max=channel.maxSeconds();long now=System.nanoTime();
            s.creditAt=now;s.lastActivity=now;s.deadline=now+max*1_000_000_000L;s.channel=channel;
            if(sessions.get(cameraId)!=s||channel.isClosed()){channel.close();throw unavailable();}
            return new Ticket(s.id,channel.codec(),8000,160,max,Instant.now().plusSeconds(max));
        }catch(RuntimeException e){remove(s,false);throw e;}
    }
    private Session owned(String cameraId,String id,String cookie){
        String owner=owner(cookie);
        Session s=sessions.get(cameraId);
        if(s==null||!s.id.equals(id)||!s.owner.equals(owner))throw new ApiException(HttpStatus.NOT_FOUND,"TALK_SESSION_MISSING","This talk session has ended or does not belong to this login.");
        return s;
    }
    public void send(String cameraId,String id,String cookie,byte[] pcm){
        // 20 ms mono PCM frames, at most 100 ms per HTTP request.
        if(pcm==null||pcm.length<320||pcm.length>1600||pcm.length%320!=0)throw ApiException.badRequest("Audio must contain 1–5 complete 20 ms PCM frames (8 kHz mono signed 16-bit LE).");
        Session s=owned(cameraId,id,cookie);
        synchronized(s){
            long now=System.nanoTime();
            if(s.channel==null||now>=s.deadline||now-s.lastActivity>5_000_000_000L||s.channel.isClosed()){
                remove(s,false);throw unavailable();
            }
            Camera camera;
            try{camera=cameras.get(cameraId);}catch(ApiException e){remove(s,false);throw unavailable();}
            if(!camera.enabled()||!camera.updatedAt().equals(s.revision)){remove(s,false);throw unavailable();}
            // Bound transmitted audio relative to real time, with 200 ms network burst allowance.
            long samples=pcm.length/2;
            s.credits=Math.min(1600,s.credits+(now-s.creditAt)*8000.0/1_000_000_000.0);s.creditAt=now;
            if(samples>s.credits)throw new ApiException(HttpStatus.TOO_MANY_REQUESTS,"TALK_AUDIO_RATE","Audio is arriving faster than real time.");
            try{s.channel.sendPcm(pcm);s.credits-=samples;s.lastActivity=System.nanoTime();}
            catch(RuntimeException e){remove(s,false);throw e;}
        }
    }
    public void stop(String cameraId,String id,String cookie){remove(owned(cameraId,id,cookie),true);}
    private void remove(Session s,boolean teardown){
        if(sessions.remove(s.cameraId,s)){
            RtspBackchannel channel=s.channel;
            if(channel!=null){if(teardown)channel.teardown();else channel.close();}
            resources.release();
        }else if(s.channel!=null)s.channel.close();
    }
    @Scheduled(fixedDelay=1000)
    public void expire(){
        long now=System.nanoTime();
        for(Session s:sessions.values()){
            RtspBackchannel channel=s.channel;
            if(now>=s.deadline||channel!=null&&(channel.isClosed()||now-s.lastActivity>5_000_000_000L))remove(s,false);
        }
    }
    @PreDestroy public void shutdown(){for(Session s:sessions.values())remove(s,false);}
    private static ApiException unavailable(){return new ApiException(HttpStatus.CONFLICT,"TALK_ENDED","The audio session is unavailable or has ended.");}
}
