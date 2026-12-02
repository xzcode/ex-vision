package io.exvision.onvif;

import com.sun.net.httpserver.HttpServer;
import io.exvision.camera.Camera;
import io.exvision.camera.CameraService;
import io.exvision.common.ApiException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class M6ProtocolTest {
    static Camera camera(int port){
        return new Camera("fixture","Fixture","Default","rtsp://127.0.0.1:8554/main","","http://127.0.0.1:"+port+"/device",
            "user",true,true,"OFF",30,"UTC","00:00","23:59",List.of(1), "UNKNOWN",Instant.now(),Instant.now());
    }
    @Test void ptzUsesAdvertisedServicesEscapesTokensAndStopsBoundedMovement() throws Exception {
        HttpServer server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        int port=server.getAddress().getPort(); List<String> commands=new CopyOnWriteArrayList<>();
        server.createContext("/device",e->{String xml=new String(e.getRequestBody().readAllBytes(),StandardCharsets.UTF_8);
            if(xml.contains("GetSystemDateAndTime"))respond(e,"<GetSystemDateAndTimeResponse/>");
            else respond(e,"<GetServicesResponse><Service><Namespace>"+OnvifService.MEDIA1+"</Namespace><XAddr>http://127.0.0.1:"+port+"/media</XAddr></Service><Service><Namespace>"+DeviceControlService.PTZ+"</Namespace><XAddr>http://127.0.0.1:"+port+"/ptz</XAddr></Service></GetServicesResponse>");});
        server.createContext("/media",e->{e.getRequestBody().readAllBytes();respond(e,"<GetProfilesResponse><Profiles token='p&amp;1'><Name>PTZ</Name><PTZConfiguration token='config'/><AudioSourceConfiguration token='audio'/><AudioOutputConfiguration token='speaker'/></Profiles><Profiles token='fixed'><Name>Fixed</Name></Profiles></GetProfilesResponse>");});
        server.createContext("/ptz",e->{String xml=new String(e.getRequestBody().readAllBytes(),StandardCharsets.UTF_8);commands.add(xml);
            respond(e,xml.contains("GetPresets")?"<GetPresetsResponse><Preset token='preset1'><Name>Gate</Name></Preset></GetPresetsResponse>":xml.contains("SetPreset")?"<SetPresetResponse><PresetToken>preset2</PresetToken></SetPresetResponse>":"<Response/>");});
        server.start();
        try{
            CameraService cameras=mock(CameraService.class);when(cameras.get("fixture")).thenReturn(camera(port));when(cameras.onvifPassword("fixture")).thenReturn("fixture-secret");
            var control=new DeviceControlService(cameras);
            var caps=control.inspect("fixture");
            assertThat(caps.profiles()).hasSize(2);
            assertThat(caps.profiles().getFirst().ptz()).isTrue();
            assertThat(caps.profiles().getFirst().audioInput()).isTrue();
            assertThat(caps.profiles().getFirst().audioOutput()).isTrue();
            assertThat(caps.profiles().getLast().ptz()).isFalse();
            assertThat(caps.talkImplemented()).isFalse();
            control.move("fixture",new DeviceControlService.Move("p&1",0.25,-0.5,0,100));
            assertThat(commands).hasSize(2);
            assertThat(commands.getFirst()).contains("ContinuousMove","p&amp;1","PT0.1S","x=\"0.25\"","y=\"-0.5\"").doesNotContain("fixture-secret");
            assertThat(commands.getLast()).contains("<tptz:Stop","<tptz:PanTilt>true");
            assertThatThrownBy(()->control.move("fixture",new DeviceControlService.Move("fixed",1,0,0,100))).isInstanceOf(ApiException.class);
            assertThatThrownBy(()->control.move("fixture",new DeviceControlService.Move("p&1",Double.NaN,0,0,100))).isInstanceOf(ApiException.class);
            assertThat(control.presets("fixture","p&1")).containsExactly(new DeviceControlService.Preset("preset1","Gate"));
            assertThat(control.savePreset("fixture",new DeviceControlService.PresetRequest("p&1",null,"Gate & yard")).token()).isEqualTo("preset2");
            control.presetAction("fixture",new DeviceControlService.PresetRequest("p&1","preset2",null),false);
            control.presetAction("fixture",new DeviceControlService.PresetRequest("p&1","preset2",null),true);
            assertThat(commands).anyMatch(x->x.contains("Gate &amp; yard")).anyMatch(x->x.contains("GotoPreset")).anyMatch(x->x.contains("RemovePreset"));
        }finally{server.stop(0);}
    }
    @Test void pullpointPreservesReferencesAndOnlyActiveMotionTamperBecomeAlarms() throws Exception {
        var doc=OnvifXml.parse("<Envelope xmlns:a='http://www.w3.org/2005/08/addressing' xmlns:v='urn:fixture'><SubscriptionReference><a:Address>http://127.0.0.1/pull</a:Address><a:ReferenceParameters><v:SubscriptionId>abc</v:SubscriptionId></a:ReferenceParameters></SubscriptionReference></Envelope>");
        String refs=OnvifEventService.references(doc);
        var wrapped=OnvifXml.parse("<Header>"+refs+"</Header>");
        assertThat(OnvifXml.text(wrapped,"string(//*[local-name()='SubscriptionId'])")).isEqualTo("abc");
        assertThat(refs).contains("IsReferenceParameter","urn:fixture");
        HttpServer server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);List<String> captured=new ArrayList<>();
        server.createContext("/pull",e->{captured.add(new String(e.getRequestBody().readAllBytes(),StandardCharsets.UTF_8));
            respond(e,"<PullMessagesResponse>"+notification("tns:RuleEngine/CellMotionDetector/Motion","Changed","IsMotion","true")+notification("tns:RuleEngine/CellMotionDetector/Motion","Changed","IsMotion","false")+notification("tns:VideoSource/Tamper","Initialized","State","true")+notification("tns:VideoSource/Tamper","Changed","State","1")+notification("tns:Other","Changed","State","true")+"</PullMessagesResponse>");});
        server.start();
        try{
            var result=OnvifEventService.request(new SoapTransport("",""),URI.create("http://127.0.0.1:"+server.getAddress().getPort()+"/pull"),OnvifEventService.PULL,"<PullMessages/>",refs);
            assertThat(captured.getFirst()).contains(OnvifEventService.PULL,"SubscriptionId","MessageID");
            assertThat(OnvifEventService.parseEvents(result)).extracting(OnvifEventService.Event::kind).containsExactly("MOTION","TAMPER");
        }finally{server.stop(0);}
    }
    static String notification(String topic,String operation,String name,String value){return "<NotificationMessage><Topic>"+topic+"</Topic><Message><Message UtcTime='2026-12-02T15:00:00Z' PropertyOperation='"+operation+"'><Data><SimpleItem Name='"+name+"' Value='"+value+"'/></Data></Message></Message></NotificationMessage>";}
    static void respond(com.sun.net.httpserver.HttpExchange exchange,String body)throws java.io.IOException{
        byte[] bytes=("<Envelope><Body>"+body+"</Body></Envelope>").getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type","application/soap+xml");exchange.sendResponseHeaders(200,bytes.length);try(var out=exchange.getResponseBody()){out.write(bytes);}
    }
}
