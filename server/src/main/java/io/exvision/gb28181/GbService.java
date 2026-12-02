package io.exvision.gb28181;

import io.exvision.camera.*;
import io.exvision.common.ApiException;
import io.exvision.onvif.OnvifXml;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.w3c.dom.Node;

/** Private-network, provisioned-device SIP/UDP receiver; SIP never runs on the WebFlux loop. */
@Service
public class GbService {
    private final GbSettings settings;private final GbRepository repo;private final GbMediaBridge bridge;private final CameraService cameras;
    private final SipDigest digest=new SipDigest();private final AtomicInteger serial=new AtomicInteger(1);private final AtomicInteger recoveryCursor=new AtomicInteger();
    private final ThreadPoolExecutor workers=new ThreadPoolExecutor(4,4,0,TimeUnit.SECONDS,new ArrayBlockingQueue<>(128),Thread.ofPlatform().daemon(true).name("gb-sip-",0).factory(),new ThreadPoolExecutor.AbortPolicy());
    private final Semaphore operations=new Semaphore(8);
    private final Object[] channelLocks=new Object[64];
    private final Map<String,Registration> registrations=new ConcurrentHashMap<>();
    private final Map<String,Transaction> transactions=new ConcurrentHashMap<>();
    private final Map<String,Query> queries=new ConcurrentHashMap<>();
    private final Map<String,Session> sessions=new ConcurrentHashMap<>();
    private final Map<String,Reply> replies=new ConcurrentHashMap<>();
    private final Set<String> opening=ConcurrentHashMap.newKeySet();
    private final Map<String,Ack> acknowledgements=new ConcurrentHashMap<>();
    private volatile DatagramSocket socket;private volatile boolean closed,closing;
    record Registration(InetSocketAddress peer,long expires,long seen){}
    record Transaction(InetSocketAddress peer,CompletableFuture<SipMessage> response){}
    record Reply(long expires,byte[] bytes){}
    record Ack(InetSocketAddress peer,long expires,byte[] bytes){}
    static final class Query {final String device,channel,kind;final List<Archive> records=new ArrayList<>();final Set<String> seen=new HashSet<>();final CompletableFuture<Query> done=new CompletableFuture<>();int total=-1;boolean truncated;Query(String device,String channel,String kind){this.device=device;this.channel=channel;this.kind=kind;}}
    record Session(String id,String device,String channel,String callId,String from,String to,String uri,int sequence,GbMediaBridge.Receiver receiver,String cameraId,boolean playback,long expires,String peerAddress,int peerPort){}
    public record Status(boolean enabled,boolean listening,String serverId,String realm,int port,String transport,int onlineDevices){}
    public record DeviceState(GbRepository.Device device,boolean online,Instant lastSeen){}
    public record Archive(String name,String start,String end,String type,String filePath){}
    public record ArchiveResult(List<Archive> records,int total,boolean truncated){}
    public record PlayRequest(Instant start,Instant end){}
    public record Playback(String id,String cameraId,Instant expiresAt){}
    public GbService(GbSettings settings,GbRepository repo,GbMediaBridge bridge,CameraService cameras){this.settings=settings;this.repo=repo;this.bridge=bridge;this.cameras=cameras;Arrays.setAll(channelLocks,i->new Object());}
    @PostConstruct public void start(){if(!settings.enabled)return;try{socket=new DatagramSocket(new InetSocketAddress(InetAddress.getByName(settings.bind),settings.port));socket.setReceiveBufferSize(262144);Thread.ofPlatform().daemon(true).name("gb-sip-listener").start(this::listen);recover();}catch(Exception e){throw new IllegalStateException("Cannot bind the configured GB28181 SIP interface",e);}}
    public Status status(){return new Status(settings.enabled,socket!=null&&!socket.isClosed(),settings.serverId,settings.realm,socket==null?settings.port:socket.getLocalPort(),"SIP/UDP; RTP/UDP",(int)registrations.values().stream().filter(r->r.expires>System.currentTimeMillis()).count());}
    public List<DeviceState> devices(){return repo.devices().stream().map(d->{Registration r=registrations.get(d.deviceId());return new DeviceState(d,r!=null&&r.expires>System.currentTimeMillis(),r==null?null:Instant.ofEpochMilli(r.seen));}).toList();}
    public GbRepository.Device provision(GbRepository.Provision p){var d=repo.save(p);disconnect(d.deviceId());return d;}
    public void delete(String id){disconnect(id);for(var c:repo.channels(id))if(c.cameraId()!=null)try{var camera=cameras.get(c.cameraId());if(camera.rtspUrl().startsWith(settings.bridgeRtsp+"/rtp/exv_"))cameras.retireOwnedSource(c.cameraId(),camera.rtspUrl(),false);}catch(ApiException ignored){}repo.delete(id);}
    private void listen(){while(!closed){try{byte[] bytes=new byte[65507];DatagramPacket packet=new DatagramPacket(bytes,bytes.length);socket.receive(packet);byte[] copy=Arrays.copyOf(bytes,packet.getLength());InetSocketAddress peer=(InetSocketAddress)packet.getSocketAddress();try{workers.execute(()->receive(copy,peer));}catch(RejectedExecutionException ignored){}}catch(Exception e){if(closed)return;}}}
    void receive(byte[] bytes,InetSocketAddress peer){try{
        SipMessage message=SipMessage.parse(bytes,bytes.length);
        if(message.status()>0){Transaction tx=transactions.get(message.key());if(tx!=null&&tx.peer.equals(peer)&&message.status()>=200)tx.response.complete(message);else{Ack ack=acknowledgements.get(message.key());if(ack!=null&&ack.peer.equals(peer)&&ack.expires>System.currentTimeMillis()&&message.status()>=200&&message.status()<300)send(ack.bytes,peer);}return;}
        if(!message.header("cseq").endsWith(" "+message.method()))return;
        String cache=peer+":"+message.key()+":"+Integer.toHexString(Arrays.hashCode(bytes));Reply reply=replies.get(cache);
        if(reply!=null&&reply.expires>System.currentTimeMillis()){send(reply.bytes,peer);return;}
        String device=SipMessage.user(message.header("from"));if(device.isBlank())return;
        if(message.method().equals("REGISTER")){register(message,peer,device,cache);return;}
        Registration registration=registrations.get(device);
        if(registration==null||registration.expires<System.currentTimeMillis()||!registration.peer.equals(peer)){respond(message,peer,403,"Forbidden",Map.of(),cache);return;}
        if(message.method().equals("MESSAGE")){message(message,device);respond(message,peer,200,"OK",Map.of(),cache);}
        else if(message.method().equals("BYE")){sessions.values().stream().filter(s->s.device.equals(device)&&s.callId.equals(message.header("call-id"))).findFirst().ifPresent(s->finish(s,false));respond(message,peer,200,"OK",Map.of(),cache);}
        else respond(message,peer,405,"Method Not Allowed",Map.of("Allow","REGISTER, MESSAGE, BYE"),cache);
    }catch(Exception ignored){/* Invalid datagrams are dropped without reflecting data or credentials. */}}
    private void register(SipMessage m,InetSocketAddress peer,String device,String cache){
        GbRepository.Device d;try{d=repo.get(device);}catch(ApiException e){respond(m,peer,403,"Forbidden",Map.of(),cache);return;}
        if(!d.enabled()){respond(m,peer,403,"Forbidden",Map.of(),cache);return;}
        if(!digest.verify(device,settings.realm,repo.password(device),m)){respond(m,peer,401,"Unauthorized",Map.of("WWW-Authenticate",digest.challenge(device,settings.realm)),cache);return;}
        int expiry;try{String v=m.header("expires");if(v.isBlank()){var matcher=java.util.regex.Pattern.compile("(?:^|;)expires=([0-9]+)").matcher(m.header("contact"));v=matcher.find()?matcher.group(1):"3600";}expiry=Integer.parseInt(v);}catch(Exception e){respond(m,peer,400,"Bad Request",Map.of(),cache);return;}
        if(expiry<0){respond(m,peer,400,"Bad Request",Map.of(),cache);return;}expiry=Math.min(3600,expiry);
        long now=System.currentTimeMillis();if(expiry==0)registrations.remove(device);else registrations.put(device,new Registration(peer,now+expiry*1000L,now));
        Map<String,String> extra=new LinkedHashMap<>();extra.put("Expires",String.valueOf(expiry));extra.put("Date",java.time.format.DateTimeFormatter.ISO_INSTANT.format(Instant.now()));if(!m.header("contact").isBlank())extra.put("Contact",m.header("contact"));respond(m,peer,200,"OK",extra,cache);
    }
    private void message(SipMessage m,String device){
        if(m.body().length()>60000)throw new IllegalArgumentException();var xml=OnvifXml.parse(m.body());String type=child(xml.getDocumentElement(),"CmdType"),sn=child(xml.getDocumentElement(),"SN"),id=child(xml.getDocumentElement(),"DeviceID");
        Registration old=registrations.get(device);if(old==null)return;
        if(type.equals("Keepalive")&&device.equals(id)){registrations.replace(device,old,new Registration(old.peer,old.expires,System.currentTimeMillis()));return;}
        Query query=queries.get(device+":"+sn);if(query==null||!query.kind.equals(type)||!query.channel.equals(id))return;
        synchronized(query){
            int total=Integer.parseInt(child(xml.getDocumentElement(),"SumNum"));if(total<0||total>1_000_000)throw new IllegalArgumentException();query.total=total;
            var items=OnvifXml.nodes(xml,"//*[local-name()='DeviceList' or local-name()='RecordList']/*[local-name()='Item']");
            for(int i=0;i<items.getLength();i++){
                Node n=items.item(i);String channel=child(n,"DeviceID");GbRepository.id(channel);
                if(type.equals("Catalog")){
                    if(query.seen.size()>=4096){query.truncated=true;break;}
                    query.seen.add(channel);repo.discovered(device,channel,child(n,"Name"),child(n,"Status").equalsIgnoreCase("ON"),child(n,"Manufacturer"));
                }else if(channel.equals(query.channel)){
                    String from=child(n,"StartTime"),to=child(n,"EndTime");parseTime(from,repo.get(device).timezone());parseTime(to,repo.get(device).timezone());
                    String key=from+"/"+to+"/"+child(n,"FilePath");if(query.seen.add(key)){if(query.records.size()<500)query.records.add(new Archive(safe(child(n,"Name"),160),from,to,safe(child(n,"Type"),40),safe(child(n,"FilePath"),1024)));else query.truncated=true;}
                }
            }
            if(query.seen.size()>=total||query.truncated)query.done.complete(query);
        }
    }
    public Map<String,Object> catalog(String device){Query q=query(device,device,"Catalog","");synchronized(q){if(!q.truncated&&q.seen.size()>=q.total)repo.completeCatalog(device,Set.copyOf(q.seen));}return Map.of("channels",repo.channels(device),"total",q.total,"truncated",q.truncated);}
    public ArchiveResult recordings(String device,String channel,Instant from,Instant to){range(from,to,Duration.ofDays(7));repo.channel(device,channel);String zone=repo.get(device).timezone();String extra="<StartTime>"+local(from,zone)+"</StartTime><EndTime>"+local(to,zone)+"</EndTime><Secrecy>0</Secrecy><Type>all</Type>";Query q=query(device,channel,"RecordInfo",extra);return new ArchiveResult(List.copyOf(q.records),q.total,q.truncated);}
    private Query query(String device,String channel,String type,String extra){return bounded(()->{
        Registration r=registered(device);String sn=String.valueOf(next());Query query=new Query(device,channel,type);String key=device+":"+sn;queries.put(key,query);
        try{String xml="<?xml version=\"1.0\" encoding=\"UTF-8\"?><Query><CmdType>"+type+"</CmdType><SN>"+sn+"</SN><DeviceID>"+channel+"</DeviceID>"+extra+"</Query>";
            Request request=request("MESSAGE",device,r,null,null,null,"Application/MANSCDP+xml",xml);SipMessage response=exchange(request,r.peer);if(response.status()!=200)throw failed("The device rejected the GB28181 query.");return query.done.get(8,TimeUnit.SECONDS);
        }catch(ApiException e){throw e;}catch(InterruptedException e){Thread.currentThread().interrupt();throw failed("The GB28181 query was interrupted.");}catch(Exception e){throw new ApiException(HttpStatus.GATEWAY_TIMEOUT,"GB_QUERY_TIMEOUT","The device did not complete its catalog or recording response.");}finally{queries.remove(key);}
    });}
    public Playback play(String device,String channel,PlayRequest range){return bounded(()->{synchronized(channelLocks[Math.floorMod((device+channel).hashCode(),channelLocks.length)]){
        var c=repo.channel(device,channel);if(range!=null&&((range.start==null)!=(range.end==null)))throw ApiException.badRequest("Both playback times are required.");boolean playback=range!=null&&range.start!=null;if(playback)range(range.start,range.end,Duration.ofMinutes(30));
        synchronized(sessions){if(!playback){var existing=sessions.values().stream().filter(s->s.device.equals(device)&&s.channel.equals(channel)&&!s.playback).findFirst();if(existing.isPresent()){Session s=existing.get();return view(s);}}}
        Registration r=registered(device);String id=UUID.randomUUID().toString();String stream="exv_"+id.replace("-","");long ssrc=Long.parseLong((playback?"1":"0")+settings.serverId.substring(3,8)+String.format(Locale.ROOT,"%04d",next()%10000));GbMediaBridge.Receiver receiver=bridge.open(stream,ssrc);opening.add(id);
        Request request=null;Session session=null;String acceptedTo=null,acceptedUri=null;
        try{
            String sdp="v=0\r\no="+settings.serverId+" 0 0 IN IP4 "+settings.advertised+"\r\ns="+(playback?"Playback":"Play")+"\r\nu="+channel+":0\r\nc=IN IP4 "+settings.advertised+"\r\nt="+(playback?range.start.getEpochSecond()+" "+range.end.getEpochSecond():"0 0")+"\r\nm=video "+receiver.port()+" RTP/AVP 96\r\na=recvonly\r\na=rtpmap:96 PS/90000\r\ny="+String.format(Locale.ROOT,"%010d",ssrc)+"\r\n";
            request=request("INVITE",channel,r,null,null,null,"application/sdp",sdp);repo.saveSession(new Session(id,device,channel,request.callId,request.from,request.to,request.uri,request.sequence,receiver,"",playback,System.currentTimeMillis()+60_000,r.peer.getAddress().getHostAddress(),r.peer.getPort()),settings.bridgeApi);SipMessage response=exchange(request,r.peer);if(response.status()!=200){ack(request,response,r.peer);throw failed("The device rejected the GB28181 video invite.");}ack(request,response,r.peer);acceptedTo=response.header("to");acceptedUri=dialogUri(response,request.uri);repo.saveSession(new Session(id,device,channel,request.callId,request.from,acceptedTo,acceptedUri,request.sequence,receiver,"",playback,System.currentTimeMillis()+60_000,r.peer.getAddress().getHostAddress(),r.peer.getPort()),settings.bridgeApi);validateAnswer(response.body(),ssrc);
            registered(device);
            String cameraId=null;
            if(!playback&&c.cameraId()!=null){try{var old=cameras.get(c.cameraId());cameraId=cameras.update(old.id(),new CameraRequest(old.name(),old.groupName(),receiver.rtsp(),"","",settings.bridgeUser,settings.bridgePassword,true,old.recordingMode(),old.retentionDays(),old.timezone(),old.scheduleStart(),old.scheduleEnd(),old.scheduleDays())).id();}catch(ApiException e){if(e.status()!=HttpStatus.NOT_FOUND)throw e;}}
            if(cameraId==null){var camera=cameras.create(new CameraRequest((playback?"Replay · ":"")+c.name(),playback?"Device playback":"GB28181",receiver.rtsp(),"","",settings.bridgeUser,settings.bridgePassword,true,"OFF",30,repo.get(device).timezone(),"00:00","23:59",List.of(1,2,3,4,5,6,7)));cameraId=camera.id();if(!playback)repo.link(device,channel,cameraId);}
            session=new Session(id,device,channel,request.callId,request.from,response.header("to"),dialogUri(response,request.uri),request.sequence,receiver,cameraId,playback,playback?System.currentTimeMillis()+Duration.between(range.start,range.end).toMillis()+60_000:Long.MAX_VALUE,r.peer.getAddress().getHostAddress(),r.peer.getPort());repo.saveSession(session,settings.bridgeApi);sessions.put(id,session);return view(session);
        }catch(Exception e){if(session!=null){sessions.putIfAbsent(session.id,session);finish(session,true);}else if(request!=null&&acceptedTo!=null){Session abandoned=new Session(id,device,channel,request.callId,request.from,acceptedTo,acceptedUri,request.sequence,receiver,"",playback,System.currentTimeMillis(),r.peer.getAddress().getHostAddress(),r.peer.getPort());sessions.put(id,abandoned);finish(abandoned,true);}else{if(request!=null)try{cancel(request,r.peer);}catch(Exception ignored){}try{bridge.close(receiver);repo.forgetSession(id);}catch(Exception ignored){}}if(e instanceof ApiException a)throw a;throw failed("Could not establish the GB28181 video session.");}finally{opening.remove(id);}
    }});}
    public List<Playback> sessions(){return sessions.values().stream().map(this::view).toList();}
    private Playback view(Session s){return new Playback(s.id,s.cameraId,s.expires==Long.MAX_VALUE?null:Instant.ofEpochMilli(s.expires));}
    public void stop(String id){Session s=sessions.get(id);if(s==null)throw ApiException.notFound("GB28181 session not found.");finish(s,true);}
    private void finish(Session s,boolean sendBye){
        if(!sessions.remove(s.id,s))return;
        boolean dialogEnded=!sendBye;
        if(sendBye)try{dialogEnded=terminateDialog(s,closing?500:3500);}catch(RuntimeException ignored){}
        boolean receiverClosed=false;try{bridge.close(s.receiver);receiverClosed=true;}catch(RuntimeException ignored){}
        retireCamera(s);if(dialogEnded&&receiverClosed)repo.forgetSession(s.id);
    }
    private boolean terminateDialog(Session s,long timeout){
        try{InetAddress address=InetAddress.getByName(s.peerAddress);if(address.isAnyLocalAddress()||address.isMulticastAddress()||address.isLinkLocalAddress())return false;
            Registration peer=new Registration(new InetSocketAddress(address,s.peerPort),Long.MAX_VALUE,System.currentTimeMillis());
            Request template=request("BYE",s.channel,peer,s.callId,s.from,s.to,"","");SipMessage original=SipMessage.parse(template.bytes,template.bytes.length);Map<String,String> h=new LinkedHashMap<>(original.headers());h.remove("content-length");int sequence=s.sequence+1;h.put("cseq",sequence+" BYE");
            byte[] bytes=SipMessage.wire("BYE "+s.uri+" SIP/2.0",h,"");Request bye=new Request(bytes,s.callId+":"+sequence+" BYE",s.callId,s.from,s.to,s.uri,sequence);
            int status=exchange(bye,peer.peer,timeout).status();return (status>=200&&status<300)||status==481;
        }catch(RuntimeException e){throw e;}catch(Exception e){return false;}
    }
    /** A persisted journal proves ownership; never sweep unrelated bridge streams. */
    private void recover(){List<Session> pending=repo.storedSessions(settings.bridgeApi).stream().filter(s->!sessions.containsKey(s.id)&&!opening.contains(s.id)&&s.receiver.stream().equals("exv_"+s.id.replace("-",""))).sorted(Comparator.comparing(Session::id)).toList();for(int i=0;i<Math.min(4,pending.size());i++){Session s=pending.get(Math.floorMod(recoveryCursor.getAndIncrement(),pending.size()));
        boolean dialogEnded=false;try{dialogEnded=terminateDialog(s,3500);}catch(RuntimeException ignored){}
        boolean receiverClosed=false;try{bridge.close(s.receiver);receiverClosed=true;}catch(RuntimeException ignored){}
        retireCamera(s);if(dialogEnded&&receiverClosed)repo.forgetSession(s.id);
    }}
    private void retireCamera(Session s){if(s.cameraId==null||s.cameraId.isBlank())return;try{cameras.retireOwnedSource(s.cameraId,s.receiver.rtsp(),s.playback);}catch(RuntimeException ignored){}}
    private void disconnect(String device){sessions.values().stream().filter(s->s.device.equals(device)).toList().forEach(s->finish(s,true));registrations.remove(device);}
    @Scheduled(fixedDelay=5000)public void expire(){long now=System.currentTimeMillis();acknowledgements.entrySet().removeIf(e->e.getValue().expires<now);if(settings.enabled&&socket!=null)recover();replies.entrySet().removeIf(e->e.getValue().expires<now);registrations.entrySet().stream().filter(e->e.getValue().expires<now||now-e.getValue().seen>180_000).map(Map.Entry::getKey).toList().forEach(this::disconnect);sessions.values().stream().filter(s->s.expires<now||!sourceActive(s)).toList().forEach(s->finish(s,true));}
    private boolean sourceActive(Session s){if(!registrations.containsKey(s.device))return false;try{var c=cameras.get(s.cameraId);return c.enabled()&&c.rtspUrl().equals(s.receiver.rtsp());}catch(RuntimeException e){return false;}}
    private Registration registered(String id){if(!settings.enabled||socket==null||closing)throw new ApiException(HttpStatus.CONFLICT,"GB_DISABLED","GB28181 is not enabled on this server.");var device=repo.get(id);Registration r=registrations.get(id);if(!device.enabled()||r==null||r.expires<System.currentTimeMillis())throw new ApiException(HttpStatus.CONFLICT,"GB_OFFLINE","The GB28181 device is not currently registered.");return r;}
    record Request(byte[] bytes,String key,String callId,String from,String to,String uri,int sequence){}
    private Request request(String method,String target,Registration r,String call,String from,String to,String contentType,String body){
        int seq=next();String uri="sip:"+target+"@"+settings.realm;String cid=call==null?UUID.randomUUID()+"@"+settings.advertised:call;
        String f=from==null?"<sip:"+settings.serverId+"@"+settings.realm+">;tag="+UUID.randomUUID().toString().replace("-",""):from;
        String t=to==null?"<sip:"+target+"@"+settings.realm+">":to;Map<String,String> h=new LinkedHashMap<>();h.put("Via","SIP/2.0/UDP "+settings.advertised+":"+socket.getLocalPort()+";rport;branch=z9hG4bK"+UUID.randomUUID().toString().replace("-",""));h.put("From",f);h.put("To",t);h.put("Call-ID",cid);h.put("CSeq",seq+" "+method);h.put("Max-Forwards","70");h.put("Contact","<sip:"+settings.serverId+"@"+settings.advertised+":"+socket.getLocalPort()+">");h.put("User-Agent","EX-Vision");if(!contentType.isBlank())h.put("Content-Type",contentType);if(method.equals("INVITE")){var ssrc=java.util.regex.Pattern.compile("(?m)^y=([0-9]{10})").matcher(body);h.put("Subject",target+":"+(ssrc.find()?ssrc.group(1):"0")+","+settings.serverId+":0");}return new Request(SipMessage.wire(method+" "+uri+" SIP/2.0",h,body),cid+":"+seq+" "+method,cid,f,t,uri,seq);
    }
    private SipMessage exchange(Request request,InetSocketAddress peer){return exchange(request,peer,7500);}
    private SipMessage exchange(Request request,InetSocketAddress peer,long budgetMillis){long deadline=System.nanoTime()+budgetMillis*1_000_000;Transaction tx=new Transaction(peer,new CompletableFuture<>());transactions.put(request.key,tx);try{long[] waits={500,1000,2000,4000};for(long wait:waits){long remaining=(deadline-System.nanoTime())/1_000_000;if(remaining<=0)break;send(request.bytes,peer);try{return tx.response.get(Math.min(wait,remaining),TimeUnit.MILLISECONDS);}catch(TimeoutException ignored){}}throw new ApiException(HttpStatus.GATEWAY_TIMEOUT,"GB_SIP_TIMEOUT","The GB28181 device did not answer the SIP transaction.");}catch(ApiException e){throw e;}catch(InterruptedException e){Thread.currentThread().interrupt();throw failed("The SIP transaction was interrupted.");}catch(Exception e){throw failed("The SIP transaction failed.");}finally{transactions.remove(request.key,tx);}}
    private void ack(Request request,SipMessage response,InetSocketAddress peer){SipMessage original=SipMessage.parse(request.bytes,request.bytes.length);Map<String,String> h=new LinkedHashMap<>(original.headers());h.remove("content-length");h.remove("content-type");h.put("to",response.header("to"));h.put("cseq",request.sequence+" ACK");if(response.status()<300)h.put("via",h.get("via").replaceAll("branch=[^;]+","branch=z9hG4bK"+UUID.randomUUID().toString().replace("-","")));byte[] bytes=SipMessage.wire("ACK "+(response.status()<300?dialogUri(response,request.uri):request.uri)+" SIP/2.0",h,"");if(response.status()<300)acknowledgements.put(request.key,new Ack(peer,System.currentTimeMillis()+32_000,bytes));send(bytes,peer);}
    static void validateAnswer(String body,long expectedSsrc){
        boolean video=false,ps=false,direction=true;String announced="";
        for(String line:body.split("\r?\n")){
            if(line.startsWith("m=")){String[] p=line.substring(2).trim().split(" +");if(p.length>=4&&p[0].equals("video")){try{video=Integer.parseInt(p[1])>0&&p[2].equals("RTP/AVP")&&Arrays.asList(p).subList(3,p.length).contains("96");}catch(NumberFormatException e){video=false;}}}
            if(line.equalsIgnoreCase("a=rtpmap:96 PS/90000"))ps=true;
            if(line.equals("a=inactive")||line.equals("a=recvonly"))direction=false;
            if(line.startsWith("y="))announced=line.substring(2).trim();
        }
        if(!video||!ps||!direction||(!announced.isBlank()&&!announced.equals(String.format(Locale.ROOT,"%010d",expectedSsrc))))throw failed("The device did not accept the supported PS/RTP/UDP video profile.");
    }
    private static String dialogUri(SipMessage response,String fallback){String contact=response.header("contact");var m=java.util.regex.Pattern.compile("<?(sip:[^ <>]{1,2000})>?").matcher(contact);return m.find()?m.group(1):fallback;}
    private static byte[] retarget(byte[] bytes,String uri){SipMessage original=SipMessage.parse(bytes,bytes.length);Map<String,String> h=new LinkedHashMap<>(original.headers());h.remove("content-length");return SipMessage.wire(original.method()+" "+uri+" SIP/2.0",h,original.body());}
    private void cancel(Request request,InetSocketAddress peer){SipMessage original=SipMessage.parse(request.bytes,request.bytes.length);Map<String,String> h=new LinkedHashMap<>(original.headers());h.remove("content-length");h.remove("content-type");h.put("cseq",request.sequence+" CANCEL");send(SipMessage.wire("CANCEL "+request.uri+" SIP/2.0",h,""),peer);}
    private void respond(SipMessage request,InetSocketAddress peer,int code,String reason,Map<String,String> extra,String cache){Map<String,String> h=new LinkedHashMap<>();for(String k:List.of("via","from","to","call-id","cseq"))h.put(k,request.header(k));if(!h.get("to").contains(";tag="))h.put("to",h.get("to")+";tag=exvision");h.putAll(extra);byte[] bytes=SipMessage.wire("SIP/2.0 "+code+" "+reason,h,"");if(replies.size()<4096)replies.put(cache,new Reply(System.currentTimeMillis()+32_000,bytes));send(bytes,peer);}
    private void send(byte[] bytes,InetSocketAddress peer){try{if(socket!=null&&!socket.isClosed())socket.send(new DatagramPacket(bytes,bytes.length,peer));}catch(Exception e){throw failed("SIP transport is unavailable.");}}
    private <T>T bounded(java.util.function.Supplier<T> op){if(!operations.tryAcquire())throw new ApiException(HttpStatus.TOO_MANY_REQUESTS,"GB_BUSY","GB28181 operations are busy. Try again shortly.");try{return op.get();}finally{operations.release();}}
    private int next(){return serial.updateAndGet(n->n>=2_000_000_000?1:n+1);}
    private static String child(Node n,String name){return OnvifXml.text(n,"string(./*[local-name()='"+name+"'])");}
    private static String safe(String s,int max){return s.replaceAll("[\\p{Cntrl}]","").substring(0,Math.min(max,s.replaceAll("[\\p{Cntrl}]","").length()));}
    static Instant parseTime(String v,String timezone){try{return OffsetDateTime.parse(v).toInstant();}catch(Exception e){return LocalDateTime.parse(v).atZone(ZoneId.of(timezone)).toInstant();}}
    private static String local(Instant t,String zone){return java.time.format.DateTimeFormatter.ISO_LOCAL_DATE_TIME.format(t.atZone(ZoneId.of(zone)).toLocalDateTime());}
    private static void range(Instant from,Instant to,Duration max){if(from==null||to==null||!to.isAfter(from)||Duration.between(from,to).compareTo(max)>0)throw ApiException.badRequest("Choose a valid device-recording interval (search: 7 days; playback: 30 minutes).");}
    private static ApiException failed(String message){return new ApiException(HttpStatus.BAD_GATEWAY,"GB_OPERATION_FAILED",message);}
    @PreDestroy public void close(){closing=true;long deadline=System.nanoTime()+8_000_000_000L;for(Session s:sessions.values().stream().toList()){if(System.nanoTime()<deadline)finish(s,true);else sessions.remove(s.id,s);}closed=true;if(socket!=null)socket.close();workers.shutdownNow();transactions.values().forEach(t->t.response.completeExceptionally(new CancellationException()));}
}
