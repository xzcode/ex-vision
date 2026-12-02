package io.exvision.onvif;

import io.exvision.camera.CameraService;
import io.exvision.common.ApiException;
import io.exvision.common.NetworkTargets;
import jakarta.annotation.PreDestroy;
import java.io.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.w3c.dom.Node;

@Service
public class DeviceArchiveService {
    static final String SEARCH="http://www.onvif.org/ver10/search/wsdl",REPLAY="http://www.onvif.org/ver10/replay/wsdl";
    private final DeviceControlService controls;private final CameraService cameras;private final String ffmpeg;
    private final Semaphore capacity=new Semaphore(4);private final Map<String,Replay> replays=new ConcurrentHashMap<>();
    public record Recording(String token,String name,Instant earliest,Instant latest,String status){}
    public record Catalog(List<Recording> recordings,boolean complete){}
    public record ReplayRequest(String recordingToken,Instant start,Instant end){}
    public record Ticket(String id,String url,Instant expiresAt){}
    private record Device(DeviceControlService.Device device,URI search,URI replay){}
    static final class Replay implements AutoCloseable {
        final String id,camera,owner,revision;final URI source;final String username,password;final Instant start,end;final long expires;
        boolean claimed;volatile boolean closed;volatile Process process;volatile RtspReplayRelay relay;final Runnable release;
        Replay(String id,String camera,String owner,String revision,URI source,String username,String password,Instant start,Instant end,Runnable release){this.id=id;this.camera=camera;this.owner=owner;this.revision=revision;this.source=source;this.username=username;this.password=password;this.start=start;this.end=end;this.expires=System.currentTimeMillis()+60_000;this.release=release;}
        public synchronized void close(){if(closed)return;closed=true;if(process!=null){process.descendants().forEach(ProcessHandle::destroyForcibly);process.destroyForcibly();}if(relay!=null)relay.close();release.run();}
    }
    public DeviceArchiveService(DeviceControlService controls,CameraService cameras,@Value("${VISION_FFMPEG:ffmpeg}")String ffmpeg){this.controls=controls;this.cameras=cameras;this.ffmpeg=ffmpeg;}
    private Device open(String id){var d=controls.open(id);var doc=d.soap().call(d.endpoint(),OnvifService.DEVICE+"/GetServices","<tds:GetServices xmlns:tds=\""+OnvifService.DEVICE+"\"><tds:IncludeCapability>false</tds:IncludeCapability></tds:GetServices>");URI search=null,replay=null;var services=OnvifXml.nodes(doc,"//*[local-name()='Service']");for(int i=0;i<services.getLength();i++){Node n=services.item(i);String ns=child(n,"Namespace");if(ns.equals(SEARCH))search=OnvifService.trustedEndpoint(d.endpoint(),child(n,"XAddr"));if(ns.equals(REPLAY))replay=OnvifService.trustedEndpoint(d.endpoint(),child(n,"XAddr"));}if(search==null)throw new ApiException(HttpStatus.CONFLICT,"DEVICE_ARCHIVE_UNAVAILABLE","The camera does not advertise ONVIF recording search (Profile G).");return new Device(d,search,replay);}
    public Catalog recordings(String id){if(!capacity.tryAcquire())throw busy();try{Device d=open(id);String token="";try{
        token=OnvifXml.text(call(d,SEARCH,"FindRecordings","<tr:Scope/><tr:MaxMatches>128</tr:MaxMatches><tr:KeepAliveTime>PT10S</tr:KeepAliveTime>"),"string(//*[local-name()='SearchToken'])");checked(token);List<Recording> result=new ArrayList<>();Set<String> seen=new HashSet<>();long deadline=System.nanoTime()+15_000_000_000L;boolean done=false;
        do{var doc=call(d,SEARCH,"GetRecordingSearchResults","<tr:SearchToken>"+esc(token)+"</tr:SearchToken><tr:MinResults>1</tr:MinResults><tr:MaxResults>"+(128-result.size())+"</tr:MaxResults><tr:WaitTime>PT1S</tr:WaitTime>");var nodes=OnvifXml.nodes(doc,"//*[local-name()='ResultList']/*[local-name()='RecordingInformation']");for(int i=0;i<nodes.getLength()&&result.size()<128;i++){Recording r=recording(nodes.item(i));if(seen.add(r.token))result.add(r);}done=OnvifXml.text(doc,"string(//*[local-name()='SearchState'])").equals("Completed");}while(!done&&result.size()<128&&System.nanoTime()<deadline);
        return new Catalog(List.copyOf(result),done&&result.size()<128);
    }finally{if(!token.isBlank())try{call(d,SEARCH,"EndSearch","<tr:SearchToken>"+esc(token)+"</tr:SearchToken>");}catch(RuntimeException ignored){}}}finally{capacity.release();}}
    public Ticket prepare(String id,ReplayRequest request,String cookie){if(request==null||request.start==null||request.end==null||!request.end.isAfter(request.start)||request.start.isBefore(Instant.parse("2000-01-01T00:00:00Z"))||Duration.between(request.start,request.end).compareTo(Duration.ofMinutes(30))>0)throw ApiException.badRequest("Choose a recording interval of up to 30 minutes.");checked(request.recordingToken);String owner=owner(cookie);if(!capacity.tryAcquire())throw busy();boolean accepted=false;try{
        Device d=open(id);if(d.replay==null)throw new ApiException(HttpStatus.CONFLICT,"DEVICE_REPLAY_UNAVAILABLE","The camera does not advertise ONVIF recording replay.");
        var info=call(d,SEARCH,"GetRecordingInformation","<tr:RecordingToken>"+esc(request.recordingToken)+"</tr:RecordingToken>");var nodes=OnvifXml.nodes(info,"//*[local-name()='RecordingInformation']");if(nodes.getLength()>0){Recording r=recording(nodes.item(0));if(r.earliest!=null&&request.end.isBefore(r.earliest)||r.latest!=null&&request.start.isAfter(r.latest))throw ApiException.badRequest("The requested interval is outside the device recording.");}
        var reply=call(d,REPLAY,"GetReplayUri","<tr:StreamSetup><tt:Stream>RTP-Unicast</tt:Stream><tt:Transport><tt:Protocol>RTSP</tt:Protocol></tt:Transport></tr:StreamSetup><tr:RecordingToken>"+esc(request.recordingToken)+"</tr:RecordingToken>");
        URI uri=NetworkTargets.validate(OnvifXml.text(reply,"string(//*[local-name()='Uri'])"),Set.of("rtsp","rtsps"),true);
        if(!sameAddress(d.device.endpoint(),uri))throw new ApiException(HttpStatus.BAD_GATEWAY,"UNTRUSTED_REPLAY_ENDPOINT","The device returned a replay endpoint on another host.");
        String ticket=UUID.randomUUID().toString();Replay replay=new Replay(ticket,id,owner,d.device.camera().updatedAt().toString(),uri,d.device.camera().username(),cameras.onvifPassword(id),request.start,request.end,()->{if(replays.remove(ticket)!=null)capacity.release();});replays.put(ticket,replay);accepted=true;return new Ticket(ticket,"/api/cameras/"+id+"/archive/replay/"+ticket,Instant.ofEpochMilli(replay.expires));
    }finally{if(!accepted)capacity.release();}}
    Replay claim(String camera,String ticket,String cookie){Replay r=replays.get(ticket);if(r==null||!r.camera.equals(camera)||!r.owner.equals(owner(cookie)))throw ApiException.notFound("Device replay expired or belongs to another session.");synchronized(r){if(r.claimed)throw ApiException.notFound("Device replay has already been used.");if(System.currentTimeMillis()>r.expires){r.close();throw ApiException.notFound("Device replay has expired.");}var c=cameras.get(camera);if(!c.enabled()||!c.updatedAt().toString().equals(r.revision)){r.close();throw new ApiException(HttpStatus.CONFLICT,"DEVICE_CHANGED","The camera configuration changed. Start replay again.");}r.claimed=true;return r;}}
    InputStream stream(Replay replay)throws IOException{synchronized(replay){if(replay.closed)throw new IOException("Device replay has stopped");try{replay.relay=new RtspReplayRelay(replay.source,replay.username,replay.password,replay.start,replay.end);
        List<String> command=List.of(ffmpeg,"-nostdin","-hide_banner","-loglevel","error","-rtsp_transport","tcp","-timeout","10000000","-i",replay.relay.localUrl(),"-t",String.valueOf(Duration.between(replay.start,replay.end).toMillis()/1000.0),"-map","0:v:0","-map","0:a?","-c:v","copy","-c:a","aac","-movflags","frag_keyframe+empty_moov+default_base_moof","-f","mp4","pipe:1");
        replay.process=new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD).start();Process p=replay.process;
        Thread.ofVirtual().name("device-replay-deadline").start(()->{try{p.waitFor(Math.min(1860,Duration.between(replay.start,replay.end).getSeconds()+60),TimeUnit.SECONDS);}catch(InterruptedException e){Thread.currentThread().interrupt();}finally{replay.close();}});
        return p.getInputStream();
    }catch(Exception e){replay.close();throw new IOException("The device replay process could not start",e);}}}
    public void stop(String camera,String ticket,String cookie){Replay r=replays.get(ticket);if(r==null)return;if(!r.camera.equals(camera)||!r.owner.equals(owner(cookie)))throw ApiException.notFound("Device replay not found.");r.close();}
    @Scheduled(fixedDelay=10000)public void expire(){long now=System.currentTimeMillis();replays.values().stream().filter(r->(r.process==null&&r.expires<now)||!unchanged(r)).toList().forEach(Replay::close);}
    private boolean unchanged(Replay r){try{var c=cameras.get(r.camera);return c.enabled()&&c.updatedAt().toString().equals(r.revision);}catch(RuntimeException e){return false;}}
    @PreDestroy public void close(){replays.values().stream().toList().forEach(Replay::close);}
    private static org.w3c.dom.Document call(Device d,String namespace,String op,String body){return d.device.soap().call(namespace.equals(SEARCH)?d.search:d.replay,namespace+"/"+op,"<tr:"+op+" xmlns:tr=\""+namespace+"\" xmlns:tt=\"http://www.onvif.org/ver10/schema\">"+body+"</tr:"+op+">");}
    private static Recording recording(Node n){String token=child(n,"RecordingToken");checked(token);return new Recording(token,OnvifXml.text(n,"string(./*[local-name()='Source']/*[local-name()='Name'])"),instant(child(n,"EarliestRecording")),instant(child(n,"LatestRecording")),child(n,"RecordingStatus"));}
    private static Instant instant(String s){try{return Instant.parse(s);}catch(Exception e){return null;}}
    private static boolean sameAddress(URI a,URI b){try{Set<java.net.InetAddress> left=Set.of(java.net.InetAddress.getAllByName(a.getHost()));return Arrays.stream(java.net.InetAddress.getAllByName(b.getHost())).allMatch(left::contains);}catch(Exception e){return false;}}
    private static String child(Node n,String name){return OnvifXml.text(n,"string(./*[local-name()='"+name+"'])");}
    private static String esc(String s){return OnvifXml.escape(s);}
    private static void checked(String s){if(s==null||s.isBlank()||s.length()>256||s.chars().anyMatch(c->c<32))throw ApiException.badRequest("Invalid recording or search token.");}
    private static String owner(String cookie){if(cookie==null||cookie.length()<32||cookie.length()>128)throw new ApiException(HttpStatus.UNAUTHORIZED,"UNAUTHORIZED","Sign in to access device recordings.");try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(cookie.getBytes(StandardCharsets.UTF_8)));}catch(Exception e){throw new IllegalStateException(e);}}
    private static ApiException busy(){return new ApiException(HttpStatus.TOO_MANY_REQUESTS,"DEVICE_ARCHIVE_BUSY","Device recording operations are busy. Stop an existing replay or try again.");}
}
