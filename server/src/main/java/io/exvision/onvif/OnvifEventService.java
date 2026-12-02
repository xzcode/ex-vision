package io.exvision.onvif;

import io.exvision.alarm.AlarmService;
import io.exvision.camera.Camera;
import io.exvision.camera.CameraService;
import io.exvision.common.ApiException;
import jakarta.annotation.PreDestroy;
import java.io.StringWriter;
import java.net.URI;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import javax.xml.XMLConstants;
import javax.xml.transform.*;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.w3c.dom.*;

@Service
public class OnvifEventService {
    static final String WSA="http://www.w3.org/2005/08/addressing";
    static final String WSN="http://docs.oasis-open.org/wsn/b-2";
    static final String MANAGER="http://docs.oasis-open.org/wsn/bw-2/SubscriptionManager/";
    static final String EVENTS=DeviceControlService.EVENTS;
    static final String CREATE=EVENTS+"/EventPortType/CreatePullPointSubscriptionRequest";
    static final String PULL=EVENTS+"/PullPointSubscription/PullMessagesRequest";
    private final CameraService cameras;
    private final DeviceControlService devices;
    private final AlarmService alarms;
    private final ThreadPoolExecutor workers=new ThreadPoolExecutor(4,4,0,TimeUnit.SECONDS,new SynchronousQueue<>(),r->{Thread t=new Thread(r,"vision-onvif-events");t.setDaemon(true);return t;});
    private final Set<String> running=ConcurrentHashMap.newKeySet();
    private final Map<String,Subscription> subscriptions=new ConcurrentHashMap<>();
    private final Map<String,Health> health=new ConcurrentHashMap<>();
    private final Map<String,Instant> retryAt=new ConcurrentHashMap<>();
    private int rotation;
    public OnvifEventService(CameraService cameras,DeviceControlService devices,AlarmService alarms){this.cameras=cameras;this.devices=devices;this.alarms=alarms;}
    public record Health(String state,int failures,Instant lastSuccess,String error){}
    record Subscription(URI uri,String references,SoapTransport soap,Instant expires,Instant cameraRevision){}
    record Event(String kind,String topic,Instant at){}
    public Health health(String id){cameras.get(id);return health.getOrDefault(id,new Health("IDLE",0,null,""));}

    @Scheduled(fixedDelayString="${VISION_EVENT_POLL_MS:1500}",initialDelay=3000)
    public void schedule(){
        Set<String> eligible = new HashSet<>();
        for (Camera camera : cameras.list()) if (camera.enabled() && !camera.onvifUrl().isBlank()) eligible.add(camera.id());
        List<AlarmService.Rule> rules=alarms.enabledRules().stream()
            .filter(r->eligible.contains(r.cameraId())&&(r.motion()||r.tamper()||r.connection())).toList();
        Set<String> enabled=new HashSet<>();rules.forEach(r->enabled.add(r.cameraId()));
        for(String id:new ArrayList<>(subscriptions.keySet()))if(!enabled.contains(id)&&!running.contains(id)){
            // No new request after disable; server-side lease expires automatically if unsubscribe fails.
            Subscription s=subscriptions.remove(id);
            if(s!=null)try{workers.execute(()->unsubscribe(s));}catch(RejectedExecutionException ignored){}
        }
        health.keySet().removeIf(id->!enabled.contains(id)&&!running.contains(id));
        retryAt.keySet().removeIf(id->!enabled.contains(id)&&!running.contains(id));
        if(rules.isEmpty())return;
        // Rotate over all rules; a fixed worker count is a resource bound, not a device-count cap.
        int start=Math.floorMod(rotation,rules.size()),submitted=0;
        for(int i=0;i<rules.size();i++){
            String id=rules.get((start+i)%rules.size()).cameraId();
            if(retryAt.getOrDefault(id,Instant.EPOCH).isAfter(Instant.now())||!running.add(id))continue;
            try{workers.execute(()->{try{poll(id);}finally{running.remove(id);}});submitted++;rotation=(start+i+1)%rules.size();}
            catch(RejectedExecutionException e){running.remove(id);break;}
            if(submitted>=4)break;
        }
    }
    private void poll(String id){
        Camera camera;
        try{camera=cameras.get(id);}catch(ApiException deleted){return;}
        if(!camera.enabled()||camera.onvifUrl().isBlank()){Subscription stale=subscriptions.remove(id);if(stale!=null)unsubscribe(stale);health.put(id,new Health("DISABLED",0,null,""));return;}
        Health before=health.getOrDefault(id,new Health("IDLE",0,null,""));
        // Prevent repeated attempts hammering a failing camera.
        try{
            Subscription s=subscriptions.get(id);
            if(s!=null&&!s.cameraRevision.equals(camera.updatedAt())){subscriptions.remove(id);unsubscribe(s);s=null;}
            if(s==null||!s.expires.isAfter(Instant.now().plusSeconds(5))){
                if(s!=null){subscriptions.remove(id);unsubscribe(s);}
                s=subscribe(camera);subscriptions.put(id,s);
            }
            Document doc=request(s.soap.fresh(),s.uri,PULL,"<tev:PullMessages xmlns:tev=\""+EVENTS+"\"><tev:Timeout>PT2S</tev:Timeout><tev:MessageLimit>64</tev:MessageLimit></tev:PullMessages>",s.references);
            subscriptions.put(id,new Subscription(s.uri,s.references,s.soap,expiry(doc,s.expires),s.cameraRevision));
            if(before.failures>=3)alarms.record(camera,"EVENT_RECOVERED","ONVIF event subscription recovered",Instant.now());
            for(Event event:parseEvents(doc))alarms.record(camera,event.kind,event.topic,event.at);
            retryAt.remove(id);
            health.put(id,new Health("ACTIVE",0,Instant.now(),""));
        }catch(Exception e){
            Subscription stale=subscriptions.remove(id);
            if(stale!=null)unsubscribe(stale);
            int failures=Math.min(1000,before.failures+1);
            String error=e instanceof ApiException a?a.code():"EVENT_POLL_FAILED";
            health.put(id,new Health("ERROR",failures,before.lastSuccess,error));
            retryAt.put(id,Instant.now().plusSeconds(Math.min(60,2L<<Math.min(5,failures))));
            if(failures==3)alarms.record(camera,"EVENT_UNREACHABLE","ONVIF event polling failed three times",Instant.now());
        }
    }
    private Subscription subscribe(Camera c){
        DeviceControlService.Device d=devices.open(c.id());
        URI endpoint=d.services().get(EVENTS);
        if(endpoint==null)throw ApiException.badRequest("Camera did not advertise an ONVIF event service.");
        Document doc=request(d.soap(),endpoint,CREATE,"<tev:CreatePullPointSubscription xmlns:tev=\""+EVENTS+"\"><tev:InitialTerminationTime>PT60S</tev:InitialTerminationTime></tev:CreatePullPointSubscription>","");
        String address=OnvifXml.text(doc,"string(//*[local-name()='SubscriptionReference']/*[local-name()='Address'])");
        URI uri=OnvifService.trustedEndpoint(d.endpoint(),address);
        return new Subscription(uri,references(doc),d.soap(),expiry(doc,Instant.now().plusSeconds(55)),c.updatedAt());
    }
    private static Instant expiry(Document doc,Instant fallback){
        try{
            Instant current=Instant.parse(OnvifXml.text(doc,"string(//*[local-name()='CurrentTime'])"));
            Instant end=Instant.parse(OnvifXml.text(doc,"string(//*[local-name()='TerminationTime'])"));
            long seconds=Math.max(0,Math.min(3600,Duration.between(current,end).getSeconds()));
            return Instant.now().plusSeconds(seconds);
        }catch(RuntimeException ignored){return fallback;}
    }
    private static void unsubscribe(Subscription s){try{request(s.soap.fresh(),s.uri,MANAGER+"UnsubscribeRequest","<wsnt:Unsubscribe xmlns:wsnt=\""+WSN+"\"/>",s.references);}catch(RuntimeException ignored){}}
    static Document request(SoapTransport soap,URI uri,String action,String body,String references){
        String headers="<a:Action xmlns:a=\""+WSA+"\">"+DeviceControlService.esc(action)+"</a:Action><a:To xmlns:a=\""+WSA+"\">"+DeviceControlService.esc(uri.toString())+"</a:To>"
            +"<a:MessageID xmlns:a=\""+WSA+"\">urn:uuid:"+UUID.randomUUID()+"</a:MessageID><a:ReplyTo xmlns:a=\""+WSA+"\"><a:Address>"+WSA+"/anonymous</a:Address></a:ReplyTo>"+references;
        return soap.call(uri,action,body,headers);
    }
    static String references(Document doc){
        NodeList list=OnvifXml.nodes(doc,"//*[local-name()='SubscriptionReference']/*[local-name()='ReferenceParameters']/*");
        if(list.getLength()>32)throw ApiException.badRequest("Too many event subscription reference parameters.");
        StringBuilder result=new StringBuilder();
        try{
            TransformerFactory factory=TransformerFactory.newInstance();
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING,true);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD,"");factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_STYLESHEET,"");
            Transformer transform=factory.newTransformer();transform.setOutputProperty(OutputKeys.OMIT_XML_DECLARATION,"yes");
            for(int i=0;i<list.getLength();i++){
                Element element=(Element)list.item(i).cloneNode(true);
                String namespace=element.getNamespaceURI();
                if(namespace!=null&&(namespace.equals(WSA)||namespace.contains("soap-envelope")||namespace.contains("wssecurity")||namespace.equals("http://schemas.xmlsoap.org/soap/envelope/")))throw ApiException.badRequest("Invalid event subscription reference parameter namespace.");
                // Preserve inherited namespace declarations required by device-specific reference parameters.
                for(Node ancestor=list.item(i);ancestor instanceof Element;ancestor=ancestor.getParentNode()){
                    NamedNodeMap attributes=ancestor.getAttributes();
                    for(int a=0;a<attributes.getLength();a++){
                        Node attribute=attributes.item(a);
                        if(XMLConstants.XMLNS_ATTRIBUTE_NS_URI.equals(attribute.getNamespaceURI())&&!element.hasAttribute(attribute.getNodeName()))element.setAttributeNS(XMLConstants.XMLNS_ATTRIBUTE_NS_URI,attribute.getNodeName(),attribute.getNodeValue());
                    }
                }
                element.setAttributeNS(WSA,"visionwsa:IsReferenceParameter","true");
                StringWriter writer=new StringWriter();transform.transform(new DOMSource(element),new StreamResult(writer));result.append(writer);
            }
        }catch(Exception e){throw ApiException.badRequest("Unsupported event subscription reference parameters.");}
        if(result.length()>16384)throw ApiException.badRequest("Event subscription reference parameters are too large.");
        return result.toString();
    }
    static List<Event> parseEvents(Document doc){
        NodeList notifications=OnvifXml.nodes(doc,"//*[local-name()='NotificationMessage']");List<Event> result=new ArrayList<>();
        for(int i=0;i<Math.min(256,notifications.getLength());i++){
            Node notification=notifications.item(i);
            String topic=OnvifXml.text(notification,"string(./*[local-name()='Topic'])").trim();
            String low=topic.toLowerCase(Locale.ROOT);
            String kind=low.contains("tamper")||low.contains("globalscenechange")?"TAMPER":low.contains("motion")?"MOTION":"";
            if(kind.isEmpty())continue;
            NodeList messages=OnvifXml.nodes(notification,".//*[local-name()='Message' and @UtcTime]");
            for(int m=0;m<messages.getLength();m++){
                Element msg=(Element)messages.item(m);
                if(Set.of("Initialized","Deleted").contains(msg.getAttribute("PropertyOperation")))continue;
                NodeList values=OnvifXml.nodes(msg,"./*[local-name()='Data']/*[local-name()='SimpleItem']");
                boolean active=false;
                for(int v=0;v<values.getLength();v++){
                    Element item=(Element)values.item(v);
                    String name=item.getAttribute("Name").toLowerCase(Locale.ROOT),value=item.getAttribute("Value").toLowerCase(Locale.ROOT);
                    if(Set.of("ismotion","motion","state","alarm","istamper","tamper","isactive","active","motionalarm","tamperalarm").contains(name)&&Set.of("true","1","active").contains(value))active=true;
                }
                if(active){Instant at;try{at=Instant.parse(msg.getAttribute("UtcTime"));}catch(Exception ignored){at=Instant.now();}result.add(new Event(kind,topic,at));}
            }
        }
        return result;
    }
    @PreDestroy public void shutdown(){workers.shutdownNow();subscriptions.clear();}
}
