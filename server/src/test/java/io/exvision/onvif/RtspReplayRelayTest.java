package io.exvision.onvif;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class RtspReplayRelayTest {
    record Message(String first,Map<String,String> headers,String body){}
    @Test void relayAuthenticatesPrivatelyAndInjectsClockRangeForActualInterleavedReplay()throws Exception{
        try(ServerSocket camera=new ServerSocket(0,1,InetAddress.getByName("127.0.0.1"))){
            String source="rtsp://127.0.0.1:"+camera.getLocalPort()+"/recording";
            CompletableFuture<Void> fixture=CompletableFuture.runAsync(()->{try(Socket s=camera.accept()){
                s.setSoTimeout(5000);Message describe=read(s.getInputStream());assertThat(describe.first).isEqualTo("DESCRIBE "+source+" RTSP/1.0");respond(s,describe,401,Map.of("WWW-Authenticate","Basic realm=\"archive\""),"");
                describe=read(s.getInputStream());assertThat(describe.headers.get("authorization")).isEqualTo("Basic "+Base64.getEncoder().encodeToString("user:private-secret".getBytes(StandardCharsets.UTF_8)));
                respond(s,describe,200,Map.of("Content-Type","application/sdp","Content-Base",source+"/"),"v=0\r\na=control:*\r\nm=video 0 RTP/AVP 96\r\na=rtpmap:96 H264/90000\r\na=control:trackID=1\r\n");
                Message setup=read(s.getInputStream());assertThat(setup.first).isEqualTo("SETUP "+source+"/trackID=1 RTSP/1.0");assertThat(setup.headers.get("require")).isEqualTo("onvif-replay");respond(s,setup,200,Map.of("Session","recording-session;timeout=60","Transport","RTP/AVP/TCP;unicast;interleaved=0-1"),"");
                Message play=read(s.getInputStream());assertThat(play.first).isEqualTo("PLAY "+source+" RTSP/1.0");assertThat(play.headers).containsEntry("range","clock=20261202T000000.000Z-20261202T000010.000Z").containsEntry("rate-control","no").containsEntry("require","onvif-replay");respond(s,play,200,Map.of("Session","recording-session"),"");
                // Wait until the client has read PLAY's response before emitting synthetic interleaved RTP.
                Message keepalive=read(s.getInputStream());assertThat(keepalive.first).startsWith("GET_PARAMETER");respond(s,keepalive,200,Map.of("Session","recording-session"),"");
                s.getOutputStream().write(new byte[]{'$',0,0,4,(byte)0x80,96,1,2});s.getOutputStream().flush();
                Message teardown=read(s.getInputStream());assertThat(teardown.first).startsWith("TEARDOWN");respond(s,teardown,200,Map.of(),"");
                Thread.sleep(100);
            }catch(Exception e){throw new CompletionException(e);}});
            try(RtspReplayRelay relay=new RtspReplayRelay(URI.create(source),"user","private-secret",Instant.parse("2026-12-02T00:00:00Z"),Instant.parse("2026-12-02T00:00:10Z"));Socket local=new Socket("127.0.0.1",URI.create(relay.localUrl()).getPort())){
                local.setSoTimeout(5000);String url=relay.localUrl();send(local,"DESCRIBE",url,1,Map.of("Accept","application/sdp"));Message describe=read(local.getInputStream());assertThat(describe.first).contains("200");assertThat(describe.body).contains("a=control:track0").doesNotContain(source,"private-secret");
                String base=describe.headers.get("content-base");send(local,"SETUP",base+"track0",2,Map.of("Transport","RTP/AVP/TCP;unicast;interleaved=0-1"));assertThat(read(local.getInputStream()).first).contains("200");
                send(local,"PLAY",base,3,Map.of("Session","recording-session","Range","npt=0.000-"));assertThat(read(local.getInputStream()).first).contains("200");
                send(local,"GET_PARAMETER",base,4,Map.of("Session","recording-session"));assertThat(read(local.getInputStream()).first).contains("200");assertThat(local.getInputStream().readNBytes(8)).containsExactly((byte)'$',(byte)0,(byte)0,(byte)4,(byte)0x80,(byte)96,(byte)1,(byte)2);
                send(local,"TEARDOWN",base,5,Map.of("Session","recording-session"));assertThat(read(local.getInputStream()).first).contains("200");
            }
            fixture.get(8,TimeUnit.SECONDS);
        }
    }
    private static void send(Socket s,String method,String uri,int seq,Map<String,String> extra)throws IOException{Map<String,String> h=new LinkedHashMap<>(extra);h.put("CSeq",String.valueOf(seq));write(s,method+" "+uri+" RTSP/1.0",h,"");}
    private static void respond(Socket s,Message request,int status,Map<String,String> extra,String body)throws IOException{Map<String,String> h=new LinkedHashMap<>(extra);h.put("CSeq",request.headers.get("cseq"));write(s,"RTSP/1.0 "+status+" Response",h,body);}
    private static void write(Socket s,String first,Map<String,String> h,String body)throws IOException{StringBuilder out=new StringBuilder(first+"\r\n");h.forEach((k,v)->out.append(k).append(": ").append(v).append("\r\n"));byte[] bytes=body.getBytes(StandardCharsets.UTF_8);out.append("Content-Length: ").append(bytes.length).append("\r\n\r\n");s.getOutputStream().write(out.toString().getBytes(StandardCharsets.US_ASCII));s.getOutputStream().write(bytes);s.getOutputStream().flush();}
    private static Message read(InputStream in)throws IOException{String first=line(in);Map<String,String> h=new LinkedHashMap<>();String s;while(!(s=line(in)).isEmpty()){int i=s.indexOf(':');h.put(s.substring(0,i).toLowerCase(Locale.ROOT),s.substring(i+1).trim());}byte[] body=in.readNBytes(Integer.parseInt(h.getOrDefault("content-length","0")));return new Message(first,h,new String(body,StandardCharsets.UTF_8));}
    private static String line(InputStream in)throws IOException{ByteArrayOutputStream b=new ByteArrayOutputStream();int c;while((c=in.read())!='\n'){if(c<0)throw new EOFException();if(c!='\r')b.write(c);}return b.toString(StandardCharsets.US_ASCII);}
}
