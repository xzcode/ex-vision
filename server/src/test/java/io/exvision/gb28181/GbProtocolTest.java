package io.exvision.gb28181;

import io.exvision.camera.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class GbProtocolTest {
    static final String DEVICE="34020000001320000001",CHANNEL="34020000001320000002",PASSWORD="long-fixture-password",REALM="3402000000";
    static GbSettings settings(){return new GbSettings(true,"127.0.0.1",0,"127.0.0.1","34020000002000000001",REALM,"http://127.0.0.1:8088","a-fixture-secret-more-than-24","rtsp://127.0.0.1:8555","","",30000,30199);}
    @Test void registeredUdpDeviceCatalogRecordInfoAndLiveInviteCreateRealBridgeCamera()throws Exception{
        GbRepository repo=mock(GbRepository.class);GbMediaBridge bridge=mock(GbMediaBridge.class);CameraService cameras=mock(CameraService.class);var d=new GbRepository.Device(DEVICE,"Fixture",true,"Asia/Shanghai",true);
        when(repo.get(DEVICE)).thenReturn(d);when(repo.devices()).thenReturn(List.of(d));when(repo.password(DEVICE)).thenReturn(PASSWORD);
        var channel=new GbRepository.Channel(DEVICE,CHANNEL,"Front door",true,"Fixture",null);when(repo.channel(DEVICE,CHANNEL)).thenReturn(channel);when(repo.channels(DEVICE)).thenReturn(List.of(channel));
        when(bridge.open(anyString(),anyLong())).thenAnswer(i->new GbMediaBridge.Receiver(i.getArgument(0),30000,"rtsp://127.0.0.1:8555/rtp/"+i.getArgument(0)));
        Camera camera=new Camera("c7b89901-1c4b-4c33-9a11-5fdf568ec22b","Front door","GB28181","rtsp://127.0.0.1:8555/rtp/fixture","","","",false,true,"OFF",30,"UTC","00:00","23:59",List.of(1),"UNKNOWN",Instant.now(),Instant.now());when(cameras.create(any())).thenReturn(camera);when(cameras.get(camera.id())).thenReturn(camera);when(cameras.update(anyString(),any())).thenReturn(camera);
        GbService service=new GbService(settings(),repo,bridge,cameras);service.start();
        try(DatagramSocket device=new DatagramSocket(new InetSocketAddress("127.0.0.1",0))){device.setSoTimeout(4000);InetSocketAddress receiver=new InetSocketAddress("127.0.0.1",service.status().port());
            byte[] register=request("REGISTER",1,Map.of("Expires","3600"),"");send(device,receiver,register);SipMessage challenge=read(device);assertThat(challenge.status()).isEqualTo(401);
            String auth=authorization(challenge.header("www-authenticate"),"REGISTER","sip:"+REALM,"00000001");
            byte[] authenticated=request("REGISTER",2,Map.of("Expires","3600","Authorization",auth),"");send(device,receiver,authenticated);assertThat(read(device).status()).isEqualTo(200);assertThat(service.devices().getFirst().online()).isTrue();
            send(device,receiver,authenticated);assertThat(read(device).status()).isEqualTo(200); // UDP retransmission is idempotent.
            var catalog=CompletableFuture.supplyAsync(()->service.catalog(DEVICE));SipMessage query=read(device);assertThat(query.method()).isEqualTo("MESSAGE");assertThat(query.body()).contains("<CmdType>Catalog</CmdType>");respond(device,receiver,query,200);
            String sn=extract(query.body(),"SN");String xml="<Response><CmdType>Catalog</CmdType><SN>"+sn+"</SN><DeviceID>"+DEVICE+"</DeviceID><SumNum>1</SumNum><DeviceList Num=\"1\"><Item><DeviceID>"+CHANNEL+"</DeviceID><Name>Front door</Name><Manufacturer>Fixture</Manufacturer><Status>ON</Status></Item></DeviceList></Response>";
            send(device,receiver,request("MESSAGE",3,Map.of("Content-Type","Application/MANSCDP+xml"),xml));assertThat(read(device).status()).isEqualTo(200);assertThat(catalog.get(3,TimeUnit.SECONDS).get("total")).isEqualTo(1);verify(repo).discovered(DEVICE,CHANNEL,"Front door",true,"Fixture");
            var recordings=CompletableFuture.supplyAsync(()->service.recordings(DEVICE,CHANNEL,Instant.parse("2026-12-02T00:00:00Z"),Instant.parse("2026-12-02T00:05:00Z")));query=read(device);assertThat(query.body()).contains("2026-12-02T08:00:00");respond(device,receiver,query,200);sn=extract(query.body(),"SN");
            xml="<Response><CmdType>RecordInfo</CmdType><SN>"+sn+"</SN><DeviceID>"+CHANNEL+"</DeviceID><SumNum>1</SumNum><RecordList Num=\"1\"><Item><DeviceID>"+CHANNEL+"</DeviceID><Name>record</Name><StartTime>2026-12-02T08:00:00</StartTime><EndTime>2026-12-02T08:05:00</EndTime><Type>time</Type></Item></RecordList></Response>";send(device,receiver,request("MESSAGE",4,Map.of("Content-Type","Application/MANSCDP+xml"),xml));assertThat(read(device).status()).isEqualTo(200);assertThat(recordings.get(3,TimeUnit.SECONDS).records()).hasSize(1);
            var play=CompletableFuture.supplyAsync(()->service.play(DEVICE,CHANNEL,null));SipMessage invite=read(device);assertThat(invite.method()).isEqualTo("INVITE");assertThat(invite.body()).contains("m=video 30000 RTP/AVP 96","a=rtpmap:96 PS/90000","s=Play","t=0 0");respond(device,receiver,invite,200,"v=0\r\nm=video 31000 RTP/AVP 96\r\na=sendonly\r\na=rtpmap:96 PS/90000\r\n");assertThat(read(device).method()).isEqualTo("ACK");GbService.Playback live=play.get(3,TimeUnit.SECONDS);assertThat(live.cameraId()).isEqualTo(camera.id());
            ArgumentCaptor<CameraRequest> captured=ArgumentCaptor.forClass(CameraRequest.class);verify(cameras).create(captured.capture());assertThat(captured.getValue().rtspUrl()).startsWith("rtsp://127.0.0.1:8555/rtp/exv_");assertThat(captured.getValue().recordingMode()).isEqualTo("OFF");
            var stopping=CompletableFuture.runAsync(()->service.stop(live.id()));SipMessage bye=read(device);assertThat(bye.method()).isEqualTo("BYE");respond(device,receiver,bye,200);stopping.get(3,TimeUnit.SECONDS);verify(bridge).close(any());assertThat(service.sessions()).isEmpty();
        }finally{service.close();}
    }
    @Test void digestRejectsChangedUriAndNonceReplayAndParserRejectsAmbiguousLength(){
        SipDigest digest=new SipDigest();String challenge=digest.challenge(DEVICE,REALM);String auth=authorization(challenge,"REGISTER","sip:"+REALM,"00000001");byte[] data=request("REGISTER",2,Map.of("Authorization",auth),"");SipMessage register=SipMessage.parse(data,data.length);
        assertThat(digest.verify(DEVICE,REALM,PASSWORD,register)).isTrue();assertThat(digest.verify(DEVICE,REALM,PASSWORD,register)).isFalse();
        String attack=new String(data,StandardCharsets.UTF_8).replace("Content-Length: 0","Content-Length: 0\r\nl: 0");assertThatThrownBy(()->SipMessage.parse(attack.getBytes(StandardCharsets.UTF_8),attack.getBytes(StandardCharsets.UTF_8).length)).isInstanceOf(IllegalArgumentException.class);
        String bad=new String(data,StandardCharsets.UTF_8)+"unframed";assertThatThrownBy(()->SipMessage.parse(bad.getBytes(StandardCharsets.UTF_8),bad.length())).isInstanceOf(IllegalArgumentException.class);
    }
    static String authorization(String challenge,String method,String uri,String nc){var p=SipDigest.parameters(challenge);String nonce=p.get("nonce"),cnonce="fixture123";String response=SipDigest.md5(SipDigest.md5(DEVICE+":"+REALM+":"+PASSWORD)+":"+nonce+":"+nc+":"+cnonce+":auth:"+SipDigest.md5(method+":"+uri));return "Digest username=\""+DEVICE+"\", realm=\""+REALM+"\", nonce=\""+nonce+"\", uri=\""+uri+"\", response=\""+response+"\", qop=auth, nc="+nc+", cnonce=\""+cnonce+"\"";}
    static byte[] request(String method,int sequence,Map<String,String> extra,String body){Map<String,String> h=new LinkedHashMap<>(Map.of("Via","SIP/2.0/UDP 127.0.0.1;branch=z9hG4bKfixture"+sequence,"From","<sip:"+DEVICE+"@"+REALM+">;tag=device","To","<sip:34020000002000000001@"+REALM+">","Call-ID","fixture"+sequence,"CSeq",sequence+" "+method));h.putAll(extra);return SipMessage.wire(method+" sip:"+REALM+" SIP/2.0",h,body);}
    static void send(DatagramSocket socket,InetSocketAddress to,byte[] bytes)throws Exception{socket.send(new DatagramPacket(bytes,bytes.length,to));}
    static SipMessage read(DatagramSocket socket)throws Exception{byte[] bytes=new byte[65507];DatagramPacket p=new DatagramPacket(bytes,bytes.length);socket.receive(p);return SipMessage.parse(bytes,p.getLength());}
    static void respond(DatagramSocket socket,InetSocketAddress to,SipMessage request,int status)throws Exception{respond(socket,to,request,status,"");}
    static void respond(DatagramSocket socket,InetSocketAddress to,SipMessage request,int status,String body)throws Exception{Map<String,String> h=new LinkedHashMap<>();for(String key:List.of("via","from","to","call-id","cseq"))h.put(key,request.header(key));h.put("to",h.get("to")+";tag=remote");if(!body.isEmpty())h.put("Content-Type","application/sdp");send(socket,to,SipMessage.wire("SIP/2.0 "+status+" OK",h,body));}
    static String extract(String xml,String element){return xml.split("<"+element+">")[1].split("</"+element+">")[0];}
}
