package io.exvision.onvif;

import io.exvision.camera.Camera;
import io.exvision.camera.CameraService;
import io.exvision.common.ApiException;
import io.exvision.common.NetworkTargets;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.*;
import java.util.concurrent.Semaphore;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.w3c.dom.Document;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

@Service
public class DeviceControlService {
    static final String PTZ = "http://www.onvif.org/ver20/ptz/wsdl";
    static final String EVENTS = "http://www.onvif.org/ver10/events/wsdl";
    static final String TT = "http://www.onvif.org/ver10/schema";
    private final CameraService cameras;
    private final Semaphore capacity = new Semaphore(8);
    private final Object[] locks = new Object[64];
    public DeviceControlService(CameraService cameras) { this.cameras = cameras; Arrays.setAll(locks, i -> new Object()); }

    record Device(Camera camera, URI endpoint, SoapTransport soap, Map<String, URI> services) {}
    record Profile(String token, String name, String ptzConfig, boolean audioInput, boolean audioOutput) {}
    public record Capability(String profileToken, String name, boolean ptz, boolean audioInput, boolean audioOutput) {}
    public record Capabilities(boolean onvif, boolean eventService, List<Capability> profiles, boolean talkImplemented) {}
    public record Preset(String token, String name) {}
    public record Move(String profileToken, double pan, double tilt, double zoom, Integer millis) {}
    public record PresetRequest(String profileToken, String token, String name) {}

    Device open(String id) {
        Camera camera = cameras.get(id);
        if (!camera.enabled() || camera.onvifUrl().isBlank())
            throw new ApiException(HttpStatus.CONFLICT, "ONVIF_UNAVAILABLE", "Enable the camera and configure its ONVIF device URL.");
        URI endpoint = NetworkTargets.http(camera.onvifUrl());
        SoapTransport soap = new SoapTransport(camera.username(), cameras.onvifPassword(id));
        // Match the clock correction used during discovery, for cameras with skewed clocks.
        try {
            Document clock = new SoapTransport("", "").call(endpoint, OnvifService.DEVICE + "/GetSystemDateAndTime",
                "<tds:GetSystemDateAndTime xmlns:tds=\"" + OnvifService.DEVICE + "\"/>");
            NodeList utc = OnvifXml.nodes(clock, "//*[local-name()='UTCDateTime']");
            if (utc.getLength() > 0) {
                Node node = utc.item(0);
                Instant remote = LocalDateTime.of(number(node,"Year"), number(node,"Month"), number(node,"Day"),
                    number(node,"Hour"), number(node,"Minute"), number(node,"Second")).toInstant(ZoneOffset.UTC);
                soap.clockOffset(Duration.between(Instant.now(), remote));
            }
        } catch (RuntimeException ignored) {}
        Map<String,URI> services = new LinkedHashMap<>();
        try {
            Document doc = soap.call(endpoint, OnvifService.DEVICE + "/GetServices",
                "<tds:GetServices xmlns:tds=\"" + OnvifService.DEVICE + "\"><tds:IncludeCapability>false</tds:IncludeCapability></tds:GetServices>");
            NodeList nodes = OnvifXml.nodes(doc, "//*[local-name()='Service']");
            for (int i=0;i<nodes.getLength();i++) {
                String ns = child(nodes.item(i), "Namespace");
                if (Set.of(PTZ, EVENTS, OnvifService.MEDIA1, OnvifService.MEDIA2).contains(ns))
                    services.put(ns, OnvifService.trustedEndpoint(endpoint, child(nodes.item(i),"XAddr")));
            }
        } catch (ApiException e) {
            if ("ONVIF_AUTHENTICATION_FAILED".equals(e.code())) throw e;
            services.clear();
        }
        if (!services.containsKey(OnvifService.MEDIA1) && !services.containsKey(OnvifService.MEDIA2)) {
            Document doc = soap.call(endpoint, OnvifService.DEVICE + "/GetCapabilities",
                "<tds:GetCapabilities xmlns:tds=\"" + OnvifService.DEVICE + "\"><tds:Category>All</tds:Category></tds:GetCapabilities>");
            Map<String,String> names = Map.of("Media",OnvifService.MEDIA1,"PTZ",PTZ,"Events",EVENTS);
            for (var entry:names.entrySet()) {
                String value=OnvifXml.text(doc,"string(//*[local-name()='Capabilities']/*[local-name()='"+entry.getKey()+"']/*[local-name()='XAddr'])");
                if (!value.isBlank()) services.putIfAbsent(entry.getValue(),OnvifService.trustedEndpoint(endpoint,value));
            }
        }
        return new Device(camera,endpoint,soap,Map.copyOf(services));
    }
    private static int number(Node node,String name) { return Integer.parseInt(OnvifXml.text(node,"string(.//*[local-name()='"+name+"'])")); }
    private static String child(Node node,String name) {return OnvifXml.text(node,"string(./*[local-name()='"+name+"'])");}
    static String esc(String value) {return OnvifXml.escape(value);}
    private static String attr(Node node,String name) { Node value=node.getAttributes()==null?null:node.getAttributes().getNamedItem(name); return value==null?"":value.getNodeValue(); }
    private static String configToken(Node node, String xpath) {
        NodeList configs=OnvifXml.nodes(node,xpath); return configs.getLength()==0?"":attr(configs.item(0),"token");
    }
    List<Profile> profiles(Device d) {
        ApiException failure=null;
        for (String ns:List.of(OnvifService.MEDIA1,OnvifService.MEDIA2)) {
            URI uri=d.services.get(ns); if(uri==null) continue;
            try {
                String type=ns.equals(OnvifService.MEDIA2)?"<tr:Type>All</tr:Type>":"";
                Document doc=d.soap.call(uri,ns+"/GetProfiles","<tr:GetProfiles xmlns:tr=\""+ns+"\">"+type+"</tr:GetProfiles>");
                List<Profile> result=parseProfiles(doc);
                if (!result.isEmpty()) return result;
            } catch(ApiException e) {failure=e;}
        }
        if(failure!=null) throw failure;
        return List.of();
    }
    static List<Profile> parseProfiles(Document doc) {
        NodeList nodes=OnvifXml.nodes(doc,"//*[local-name()='GetProfilesResponse']/*[local-name()='Profiles']");
        List<Profile> result=new ArrayList<>();
        for(int i=0;i<Math.min(nodes.getLength(),128);i++){
            Node n=nodes.item(i);String token=attr(n,"token");
            if(token.isBlank()||token.length()>256)continue;
            String ptz=configToken(n,".//*[local-name()='PTZConfiguration' or (local-name()='PTZ' and @token)]");
            boolean audioIn=OnvifXml.nodes(n,".//*[local-name()='AudioSourceConfiguration' or local-name()='AudioSource' or local-name()='AudioEncoderConfiguration' or local-name()='AudioEncoder']").getLength()>0;
            boolean audioOut=OnvifXml.nodes(n,".//*[local-name()='AudioOutputConfiguration' or local-name()='AudioOutput' or local-name()='AudioDecoderConfiguration' or local-name()='AudioDecoder']").getLength()>0;
            result.add(new Profile(token,child(n,"Name"),ptz,audioIn,audioOut));
        }
        return List.copyOf(result);
    }
    private <T>T bounded(String id,java.util.function.Supplier<T> op){
        if(!capacity.tryAcquire())throw new ApiException(HttpStatus.TOO_MANY_REQUESTS,"ONVIF_BUSY","Device controls are busy.");
        try{synchronized(locks[Math.floorMod(id.hashCode(),locks.length)]){return op.get();}}finally{capacity.release();}
    }
    public Capabilities inspect(String id){
        Camera c=cameras.get(id);
        if(!c.enabled()||c.onvifUrl().isBlank())return new Capabilities(false,false,List.of(),c.enabled());
        return bounded(id,()->{Device d=open(id);return new Capabilities(true,d.services.containsKey(EVENTS),
            profiles(d).stream().map(p->new Capability(p.token,p.name,d.services.containsKey(PTZ)&&!p.ptzConfig.isBlank(),p.audioInput,p.audioOutput)).toList(),true);});
    }
    private static String checkedToken(String token){if(token==null||token.isBlank()||token.length()>256||token.chars().anyMatch(x->x<32))throw ApiException.badRequest("Select a valid device profile or preset.");return esc(token);}
    private String profile(Device d,String token) {
        checkedToken(token);
        if(!d.services.containsKey(PTZ)||profiles(d).stream().noneMatch(p->p.token.equals(token)&&!p.ptzConfig.isBlank()))
            throw new ApiException(HttpStatus.CONFLICT,"PTZ_UNAVAILABLE","This camera profile does not advertise PTZ.");
        return "<tptz:ProfileToken>"+esc(token)+"</tptz:ProfileToken>";
    }
    private Document ptz(Device d,String operation,String content){
        return d.soap.call(d.services.get(PTZ),PTZ+"/"+operation,"<tptz:"+operation+" xmlns:tptz=\""+PTZ+"\" xmlns:tt=\""+TT+"\">"+content+"</tptz:"+operation+">");
    }
    static int moveMillis(Move m) {
        if(m==null||!validAxis(m.pan)||!validAxis(m.tilt)||!validAxis(m.zoom)||(m.pan==0&&m.tilt==0&&m.zoom==0))throw ApiException.badRequest("PTZ velocity must be within -1 to 1 and nonzero.");
        int ms=m.millis==null?350:m.millis;
        if(ms<100||ms>1000)throw ApiException.badRequest("PTZ pulse must be 100–1000 ms.");
        return ms;
    }
    private static boolean validAxis(double value){return Double.isFinite(value)&&Math.abs(value)<=1;}
    public void move(String id,Move m){
        int ms=moveMillis(m);
        bounded(id,()->{
            Device d=open(id);String p=profile(d,m.profileToken);
            String velocity="<tptz:Velocity>"+(m.pan!=0||m.tilt!=0?"<tt:PanTilt x=\""+m.pan+"\" y=\""+m.tilt+"\"/>":"")
                    +(m.zoom!=0?"<tt:Zoom x=\""+m.zoom+"\"/>":"")+"</tptz:Velocity>";
            // Short device-side timeout plus explicit stop. Never leave a continuous motion session open.
            try{ptz(d,"ContinuousMove",p+velocity+"<tptz:Timeout>"+Duration.ofMillis(ms)+"</tptz:Timeout>");
                try{Thread.sleep(ms);}catch(InterruptedException e){Thread.currentThread().interrupt();}
            }finally{ptz(d,"Stop",p+"<tptz:PanTilt>"+(m.pan!=0||m.tilt!=0)+"</tptz:PanTilt><tptz:Zoom>"+(m.zoom!=0)+"</tptz:Zoom>");}
            return null;
        });
    }
    public void stop(String id,String token){bounded(id,()->{Device d=open(id);ptz(d,"Stop",profile(d,token)+"<tptz:PanTilt>true</tptz:PanTilt><tptz:Zoom>true</tptz:Zoom>");return null;});}
    public List<Preset> presets(String id,String token){return bounded(id,()->{
        Device d=open(id);Document doc=ptz(d,"GetPresets",profile(d,token));NodeList nodes=OnvifXml.nodes(doc,"//*[local-name()='GetPresetsResponse']/*[local-name()='Preset']");
        List<Preset> result=new ArrayList<>();for(int i=0;i<Math.min(nodes.getLength(),512);i++){Node n=nodes.item(i);String t=attr(n,"token");if(!t.isBlank()&&t.length()<=256)result.add(new Preset(t,child(n,"Name")));}return result;
    });}
    public Preset savePreset(String id,PresetRequest r){if(r==null||r.name==null||r.name.isBlank()||r.name.length()>160)throw ApiException.badRequest("Enter a preset name (1–160 characters).");
        return bounded(id,()->{Device d=open(id);String body=profile(d,r.profileToken)+"<tptz:PresetName>"+esc(r.name)+"</tptz:PresetName>";
            if(r.token!=null&&!r.token.isBlank())body+="<tptz:PresetToken>"+checkedToken(r.token)+"</tptz:PresetToken>";
            String t=OnvifXml.text(ptz(d,"SetPreset",body),"string(//*[local-name()='PresetToken'])");checkedToken(t);return new Preset(t,r.name);});}
    public void presetAction(String id,PresetRequest r,boolean remove){if(r==null)throw ApiException.badRequest("Choose a preset.");
        bounded(id,()->{Device d=open(id);ptz(d,remove?"RemovePreset":"GotoPreset",profile(d,r.profileToken)+"<tptz:PresetToken>"+checkedToken(r.token)+"</tptz:PresetToken>");return null;});}
}
