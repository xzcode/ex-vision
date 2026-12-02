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
            var response=client.send(HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(5)).header("Content-Type","application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString(body)).build(),HttpResponse.BodyHandlers.ofInputStream());
            try(var input=response.body()){
                byte[] bytes=input.readNBytes(65537);if(bytes.length>65536||response.statusCode()!=200)throw new Exception();
                JsonNode result=json.readTree(bytes);if(result.path("code").asInt(-1)!=0)throw new ApiException(HttpStatus.BAD_GATEWAY,"GB_BRIDGE_REJECTED","The GB28181 media bridge rejected the operation.");return result;
            }
        }catch(ApiException e){throw e;}catch(InterruptedException e){Thread.currentThread().interrupt();throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE,"GB_INTERRUPTED","The GB28181 operation was interrupted.");}
        catch(Exception e){throw new ApiException(HttpStatus.BAD_GATEWAY,"GB_BRIDGE_UNAVAILABLE","Cannot reach the configured GB28181 media bridge.");}
    }
    private static String enc(String s){return URLEncoder.encode(s,StandardCharsets.UTF_8);}
}
