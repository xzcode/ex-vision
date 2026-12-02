package io.exvision.gb28181;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.exvision.common.ApiException;
import io.exvision.common.NetworkTargets;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/** Media stays server-side: browsers receive the usual authenticated MediaMTX tickets. */
@Service
public class GbMediaBridge {
    private final GbSettings settings;private final ObjectMapper json;
    private final HttpClient client=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).followRedirects(HttpClient.Redirect.NEVER).build();
    private final Set<Integer> ports=new HashSet<>();
    public record Receiver(String stream,int port,String rtsp){}
    public GbMediaBridge(GbSettings settings,ObjectMapper json){this.settings=settings;this.json=json;}
    public synchronized Receiver open(String stream,long ssrc){
        if(!settings.enabled)throw new ApiException(HttpStatus.CONFLICT,"GB_DISABLED","Configure and enable the GB28181 receiver first.");
        for(int port=settings.rtpStart;port<=settings.rtpEnd;port+=2){
            if(ports.contains(port))continue;
            try{
                call("openRtpServer",Map.of("port",String.valueOf(port),"tcp_mode","0","stream_id",stream,"ssrc",Long.toUnsignedString(ssrc),"re_use_port","0"));
                ports.add(port);return new Receiver(stream,port,settings.bridgeRtsp+"/rtp/"+stream);
            }catch(ApiException e){if(!e.code().equals("GB_BRIDGE_REJECTED"))throw e;}
        }
        throw new ApiException(HttpStatus.TOO_MANY_REQUESTS,"GB_RTP_BUSY","All configured GB28181 RTP ports are in use.");
    }
    public synchronized void close(Receiver receiver){try{call("closeRtpServer",Map.of("stream_id",receiver.stream));}finally{ports.remove(receiver.port);}}
    private JsonNode call(String operation,Map<String,String> values){
        try{
            URI uri=NetworkTargets.http(settings.bridgeApi+"/index/api/"+operation);Map<String,String> p=new LinkedHashMap<>(values);p.put("secret",settings.bridgeSecret);
            String body=p.entrySet().stream().map(e->enc(e.getKey())+"="+enc(e.getValue())).collect(java.util.stream.Collectors.joining("&"));
            var future=client.sendAsync(HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(5)).header("Content-Type","application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString(body)).build(),ignored->new BoundedBody());
            HttpResponse<byte[]> response;try{response=future.get(5,java.util.concurrent.TimeUnit.SECONDS);}catch(Exception e){future.cancel(true);throw e;}
            if(response.statusCode()!=200)throw new Exception();
            JsonNode result=json.readTree(response.body());if(result.path("code").asInt(-1)!=0)throw new ApiException(HttpStatus.BAD_GATEWAY,"GB_BRIDGE_REJECTED","The GB28181 media bridge rejected the operation.");return result;
        }catch(ApiException e){throw e;}catch(InterruptedException e){Thread.currentThread().interrupt();throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE,"GB_INTERRUPTED","The GB28181 operation was interrupted.");}
        catch(Exception e){throw new ApiException(HttpStatus.BAD_GATEWAY,"GB_BRIDGE_UNAVAILABLE","Cannot reach the configured GB28181 media bridge.");}
    }
    private static final class BoundedBody implements HttpResponse.BodySubscriber<byte[]> {
        private final java.io.ByteArrayOutputStream body=new java.io.ByteArrayOutputStream();
        private final java.util.concurrent.CompletableFuture<byte[]> done=new java.util.concurrent.CompletableFuture<>();
        private java.util.concurrent.Flow.Subscription subscription;
        public java.util.concurrent.CompletionStage<byte[]> getBody(){return done;}
        public void onSubscribe(java.util.concurrent.Flow.Subscription s){subscription=s;s.request(1);}
        public void onNext(List<java.nio.ByteBuffer> values){for(var value:values){if(body.size()+value.remaining()>65536){subscription.cancel();done.completeExceptionally(new java.io.IOException("Bridge response limit"));return;}byte[] bytes=new byte[value.remaining()];value.get(bytes);body.writeBytes(bytes);}subscription.request(1);}
        public void onError(Throwable e){done.completeExceptionally(e);}
        public void onComplete(){done.complete(body.toByteArray());}
    }
    private static String enc(String s){return URLEncoder.encode(s,StandardCharsets.UTF_8);}
}
