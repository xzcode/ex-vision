package io.exvision.talk;

import io.exvision.auth.AuthService;
import io.exvision.camera.Camera;
import io.exvision.camera.CameraService;
import io.exvision.common.ApiException;
import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class TalkBackchannelTest {
    private static final String COOKIE="first-login-session-0123456789-abcdef";
    private static final String OTHER="other-login-session-0123456789-abcdef";
    record Request(String method,String uri,Map<String,String> headers){}
    static Request request(InputStream in)throws IOException{
        String first=line(in);String[] parts=first.split(" ");
        Map<String,String> headers=new HashMap<>();
        for(String h;(h=line(in)).length()>0;){
            int colon=h.indexOf(':');headers.put(h.substring(0,colon).toLowerCase(Locale.ROOT),h.substring(colon+1).trim());
        }
        return new Request(parts[0],parts[1],headers);
    }
    static String line(InputStream input)throws IOException{
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        for(int c;(c=input.read())!='\n';){
            if(c==-1)throw new EOFException();if(c!='\r')bytes.write(c);
        }
        return bytes.toString(StandardCharsets.UTF_8);
    }
    static void reply(OutputStream out,Request req,String status,Map<String,String> headers,String body)throws IOException{
        byte[] bytes=body.getBytes(StandardCharsets.UTF_8);
        StringBuilder text=new StringBuilder("RTSP/1.0 "+status+"\r\nCSeq: "+req.headers.get("cseq")+"\r\n");
        headers.forEach((k,v)->text.append(k).append(": ").append(v).append("\r\n"));
        text.append("Content-Length: ").append(bytes.length).append("\r\n\r\n");
        out.write(text.toString().getBytes(StandardCharsets.UTF_8));out.write(bytes);out.flush();
    }
    static String sha(String value)throws Exception{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));}
    static void verifyDigest(Request req)throws Exception{
        assertThat(req.headers.get("require")).isEqualTo(RtspBackchannel.REQUIRE);
        String auth=req.headers.get("authorization");assertThat(auth).startsWith("Digest ");
        Map<String,String> fields=new HashMap<>();
        Matcher matcher=Pattern.compile("([a-zA-Z0-9_-]+)=(?:\"([^\"]*)\"|([^, ]+))").matcher(auth);
        while(matcher.find())fields.put(matcher.group(1),matcher.group(2)!=null?matcher.group(2):matcher.group(3));
        assertThat(fields.get("username")).isEqualTo("operator");
        assertThat(fields.get("uri")).isEqualTo(req.uri);
        assertThat(fields.get("qop")).isEqualTo("auth");
        assertThat(fields.get("response")).isEqualTo(sha(sha("operator:fixture:secret")+":nonce-123:"+fields.get("nc")+":"+fields.get("cnonce")+":auth:"+sha(req.method+":"+req.uri)));
    }
    static byte[] frame(InputStream in,int expectedChannel)throws IOException{
        assertThat(in.read()).isEqualTo((int)'$');
        assertThat(in.read()).isEqualTo(expectedChannel);
        int len=(in.read()<<8)|in.read();return in.readNBytes(len);
    }
    static Camera camera(String url){
        return new Camera("camera","Camera","Default",url,"","","operator",true,true,"OFF",30,"UTC","00:00","23:59",List.of(1),"UNKNOWN",Instant.now(),Instant.now());
    }
    @Test void negotiatesDigestSdpAndSendsActualG711RtpWithExclusiveSession()throws Exception{
        try(ServerSocket fixture=new ServerSocket(0,1,InetAddress.getByName("127.0.0.1"))){
            fixture.setSoTimeout(7000);
            String url="rtsp://127.0.0.1:"+fixture.getLocalPort()+"/main";
            CompletableFuture<List<byte[]>> received=new CompletableFuture<>();
            Thread thread=Thread.startVirtualThread(()->{
                try(Socket socket=fixture.accept()){
                    socket.setSoTimeout(7000);
                    InputStream in=new BufferedInputStream(socket.getInputStream());OutputStream out=socket.getOutputStream();
                    Request first=request(in);assertThat(first.method).isEqualTo("DESCRIBE");
                    assertThat(first.headers.get("require")).isEqualTo(RtspBackchannel.REQUIRE);
                    reply(out,first,"401 Unauthorized",Map.of("WWW-Authenticate","Digest realm=\"fixture\", nonce=\"nonce-123\", algorithm=SHA-256, qop=\"auth\""),"");
                    Request describe=request(in);verifyDigest(describe);
                    String sdp="v=0\r\ns=Camera\r\na=control:*\r\nm=video 0 RTP/AVP 96\r\na=recvonly\r\na=control:video\r\nm=audio 0 RTP/AVP 0\r\na=recvonly\r\na=control:listen\r\nm=audio 0 RTP/AVP 97\r\na=sendonly\r\na=rtpmap:97 PCMA/8000/1\r\na=control:talk\r\n";
                    reply(out,describe,"200 OK",Map.of("Content-Type","application/sdp","Content-Base",url+"/"),sdp);
                    Request setup=request(in);verifyDigest(setup);assertThat(setup.method).isEqualTo("SETUP");assertThat(setup.uri).isEqualTo(url+"/talk");
                    assertThat(setup.headers.get("transport")).contains("RTP/AVP/TCP","interleaved=0-1");
                    reply(out,setup,"200 OK",Map.of("Transport","RTP/AVP/TCP;unicast;interleaved=4-5","Session","fixture-session;timeout=60"),"");
                    Request play=request(in);verifyDigest(play);assertThat(play.method).isEqualTo("PLAY");assertThat(play.uri).isEqualTo(url);
                    assertThat(play.headers.get("session")).isEqualTo("fixture-session");
                    reply(out,play,"200 OK",Map.of("Session","fixture-session"),"");
                    byte[] a=frame(in,4),b=frame(in,4);
                    Request end=request(in);verifyDigest(end);assertThat(end.method).isEqualTo("TEARDOWN");
                    received.complete(List.of(a,b));
                }catch(Throwable e){received.completeExceptionally(e);}
            });
            CameraService cameras=mock(CameraService.class);AuthService auth=mock(AuthService.class);
            when(cameras.get("camera")).thenReturn(camera(url));when(cameras.onvifPassword("camera")).thenReturn("secret");when(auth.authenticate(COOKIE)).thenReturn(Optional.of("operator"));
            // Return the same camera revision across lookups.
            Camera configured=camera(url);when(cameras.get("camera")).thenReturn(configured);
            TalkService service=new TalkService(cameras,auth);
            try{
                var ticket=service.start("camera",COOKIE);
                assertThat(ticket.codec()).isEqualTo("PCMA");assertThat(ticket.sampleRate()).isEqualTo(8000);assertThat(ticket.frameSamples()).isEqualTo(160);assertThat(ticket.maxSeconds()).isEqualTo(25);
                assertThatThrownBy(()->service.start("camera",OTHER)).isInstanceOf(ApiException.class).hasMessageContaining("already");
                assertThatThrownBy(()->service.send("camera",ticket.id(),OTHER,new byte[320])).isInstanceOf(ApiException.class);
                assertThatThrownBy(()->service.send("camera",ticket.id(),COOKIE,new byte[321])).isInstanceOf(ApiException.class);
                byte[] pcm=new byte[640];ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN).putShort((short)0).putShort((short)-1).putShort((short)1234);
                service.send("camera",ticket.id(),COOKIE,pcm);
                service.stop("camera",ticket.id(),COOKIE);
                List<byte[]> packets=received.get(8,TimeUnit.SECONDS);
                assertThat(packets).hasSize(2);assertThat(packets.get(0)).hasSize(172);assertThat(packets.get(1)).hasSize(172);
                ByteBuffer a=ByteBuffer.wrap(packets.get(0)),b=ByteBuffer.wrap(packets.get(1));
                assertThat(a.get()&255).isEqualTo(0x80);assertThat(a.get()&127).isEqualTo(97);
                assertThat(b.get()&255).isEqualTo(0x80);assertThat(b.get()&127).isEqualTo(97);
                assertThat((b.getShort()-a.getShort())&65535).isEqualTo(1);
                assertThat(b.getInt()-a.getInt()).isEqualTo(160);assertThat(b.getInt()).isEqualTo(a.getInt());
                assertThat(a.get()&255).isEqualTo(0xd5);assertThat(a.get()&255).isEqualTo(0x55);assertThat(a.get()).isEqualTo(RtspBackchannel.encodeAlaw((short)1234));
                assertThatThrownBy(()->service.send("camera",ticket.id(),COOKIE,new byte[320])).isInstanceOf(ApiException.class);
            }finally{service.shutdown();thread.join(1000);}
        }
    }
    @Test void rejectsReceiveOnlyAndCrossHostSdpAndEncodesG711Silence(){
        URI uri=URI.create("rtsp://127.0.0.1:8554/main/");
        assertThatThrownBy(()->RtspBackchannel.parseSdp(uri,uri,"m=audio 0 RTP/AVP 0\r\na=recvonly\r\na=control:listen\r\n")).isInstanceOf(ApiException.class);
        assertThatThrownBy(()->RtspBackchannel.parseSdp(uri,uri,"m=audio 0 RTP/AVP 8\r\na=sendonly\r\na=control:rtsp://127.0.0.2:8554/talk\r\n")).isInstanceOf(ApiException.class).hasMessageContaining("unsafe");
        assertThat(RtspBackchannel.encodeMulaw((short)0)&255).isEqualTo(0xff);
        assertThat(RtspBackchannel.encodeMulaw((short)-1)&255).isEqualTo(0x7f);
        assertThat(RtspBackchannel.encodeAlaw((short)0)&255).isEqualTo(0xd5);
        assertThat(RtspBackchannel.encodeAlaw((short)-1)&255).isEqualTo(0x55);
        var description=RtspBackchannel.parseSdp(uri,uri,"m=audio 0 RTP/AVP 0\r\na=sendonly\r\na=control:talk\r\n");
        assertThat(description.track().payload()).isZero();assertThat(description.track().alaw()).isFalse();
    }
}
