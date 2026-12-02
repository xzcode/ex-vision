package io.exvision.onvif;

import io.exvision.common.ApiException;
import io.exvision.common.NetworkTargets;
import java.net.DatagramPacket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.MulticastSocket;
import java.net.NetworkInterface;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.w3c.dom.Document;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

@Service
public class OnvifService {
    static final String DEVICE = "http://www.onvif.org/ver10/device/wsdl";
    static final String MEDIA1 = "http://www.onvif.org/ver10/media/wsdl";
    static final String MEDIA2 = "http://www.onvif.org/ver20/media/wsdl";
    private final Semaphore operations = new Semaphore(4);

    public DiscoveryResult discover() {
        acquire();
        try {
            Map<String, DiscoveredDevice> devices = new LinkedHashMap<>();
            List<String> warnings = new ArrayList<>();
            String messageId = "uuid:" + UUID.randomUUID();
            String probe = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><s:Envelope xmlns:s=\"http://www.w3.org/2003/05/soap-envelope\" xmlns:a=\"http://schemas.xmlsoap.org/ws/2004/08/addressing\" xmlns:d=\"http://schemas.xmlsoap.org/ws/2005/04/discovery\"><s:Header><a:MessageID>" + messageId + "</a:MessageID><a:To>urn:schemas-xmlsoap-org:ws:2005:04:discovery</a:To><a:Action>http://schemas.xmlsoap.org/ws/2005/04/discovery/Probe</a:Action></s:Header><s:Body><d:Probe/></s:Body></s:Envelope>";
            byte[] payload = probe.getBytes(StandardCharsets.UTF_8);
            try (MulticastSocket socket = new MulticastSocket(0)) {
                socket.setTimeToLive(1);
                socket.setSoTimeout(300);
                DatagramPacket packet = new DatagramPacket(payload, payload.length, InetAddress.getByName("239.255.255.250"), 3702);
                int sent = 0;
                for (NetworkInterface network : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                    if (!network.isUp() || network.isLoopback() || !network.supportsMulticast() || Collections.list(network.getInetAddresses()).stream().noneMatch(address -> address instanceof Inet4Address)) continue;
                    try { socket.setNetworkInterface(network); socket.send(packet); sent++; }
                    catch (java.io.IOException ignored) { warnings.add("A network interface could not send a discovery probe."); }
                }
                if (sent == 0) { socket.send(packet); warnings.add("Discovery used the default network interface."); }
                long deadline = System.nanoTime() + Duration.ofSeconds(3).toNanos();
                byte[] buffer = new byte[65_507];
                while (System.nanoTime() < deadline) {
                    DatagramPacket reply = new DatagramPacket(buffer, buffer.length);
                    try {
                        socket.receive(reply);
                        String xml = new String(reply.getData(), reply.getOffset(), reply.getLength(), StandardCharsets.UTF_8);
                        for (DiscoveredDevice device : parseDiscovery(xml, messageId)) devices.putIfAbsent(device.endpoint(), device);
                    } catch (java.net.SocketTimeoutException ignored) { }
                    catch (ApiException ignored) { /* A multicast peer may send unrelated or malformed XML. */ }
                }
            } catch (Exception e) { warnings.add("WS-Discovery is unavailable on this network. Add a device by its ONVIF address or RTSP URL."); }
            if (devices.isEmpty()) warnings.add("No cameras responded. Discovery covers directly attached IPv4 multicast networks; routed networks and container bridges may require manual addresses or host networking.");
            return new DiscoveryResult(List.copyOf(devices.values()), warnings.stream().distinct().toList());
        } finally { operations.release(); }
    }

    public static List<DiscoveredDevice> parseDiscovery(String xml, String expectedMessageId) {
        Document document = OnvifXml.parse(xml);
        String relatesTo = OnvifXml.text(document, "string(//*[local-name()='RelatesTo'])");
        if (!relatesTo.isEmpty() && !relatesTo.equals(expectedMessageId)) return List.of();
        NodeList matches = OnvifXml.nodes(document, "//*[local-name()='ProbeMatch']");
        List<DiscoveredDevice> devices = new ArrayList<>();
        for (int i = 0; i < matches.getLength(); i++) {
            Node match = matches.item(i);
            List<String> addresses = words(OnvifXml.text(match, "string(./*[local-name()='XAddrs'])")).stream().filter(address -> {
                try { NetworkTargets.validate(address, Set.of("http", "https"), false); return true; }
                catch (ApiException ignored) { return false; }
            }).toList();
            List<String> scopes = words(OnvifXml.text(match, "string(./*[local-name()='Scopes'])"));
            for (String address : addresses) {
                try {
                    URI endpoint = NetworkTargets.validate(address, Set.of("http", "https"), false);
                    String name = scopes.stream().filter(scope -> scope.startsWith("onvif://www.onvif.org/name/")).findFirst().map(scope -> URLDecoder.decode(scope.substring("onvif://www.onvif.org/name/".length()), StandardCharsets.UTF_8)).orElse(endpoint.getHost());
                    devices.add(new DiscoveredDevice(endpoint.toASCIIString(), shortText(name, 160), addresses, scopes));
                } catch (ApiException ignored) { }
            }
        }
        return devices;
    }

    public ProfilesResult profiles(ProfilesRequest request) {
        acquire();
        try {
            URI endpoint = NetworkTargets.http(request.endpoint());
            String username = request.username() == null ? "" : request.username();
            String password = request.password() == null ? "" : request.password();
            if (username.length() > 256 || password.length() > 1024 || username.chars().anyMatch(c -> c < 32) || password.indexOf('\0') >= 0) throw ApiException.badRequest("Invalid ONVIF credentials.");
            SoapTransport transport = new SoapTransport(username, password);
            List<String> warnings = new ArrayList<>();
            try {
                Document clock = new SoapTransport("", "").call(endpoint, DEVICE + "/GetSystemDateAndTime", "<tds:GetSystemDateAndTime xmlns:tds=\"" + DEVICE + "\"/>");
                NodeList utc = OnvifXml.nodes(clock, "//*[local-name()='UTCDateTime']");
                if (utc.getLength() > 0) {
                    Node time = utc.item(0);
                    Instant remote = LocalDateTime.of(number(time, "Year"), number(time, "Month"), number(time, "Day"), number(time, "Hour"), number(time, "Minute"), number(time, "Second")).toInstant(ZoneOffset.UTC);
                    Duration offset = Duration.between(Instant.now(), remote);
                    transport.clockOffset(offset);
                    if (Math.abs(offset.toSeconds()) > 300) warnings.add("The device clock differs from the server by more than five minutes. Authentication was adjusted; synchronize the camera clock for accurate recordings.");
                }
            } catch (Exception ignored) { /* Some devices require authentication even for clock queries. */ }

            List<ServiceEndpoint> endpoints = new ArrayList<>();
            try {
                Document services = transport.call(endpoint, DEVICE + "/GetServices", "<tds:GetServices xmlns:tds=\"" + DEVICE + "\"><tds:IncludeCapability>false</tds:IncludeCapability></tds:GetServices>");
                NodeList nodes = OnvifXml.nodes(services, "//*[local-name()='Service']");
                for (int i = 0; i < nodes.getLength(); i++) {
                    String namespace = OnvifXml.text(nodes.item(i), "string(./*[local-name()='Namespace'])");
                    if (!namespace.equals(MEDIA1) && !namespace.equals(MEDIA2)) continue;
                    URI media = trustedEndpoint(endpoint, OnvifXml.text(nodes.item(i), "string(./*[local-name()='XAddr'])"));
                    endpoints.add(new ServiceEndpoint(namespace, media));
                }
            } catch (ApiException e) { warnings.add("GetServices was unavailable; trying the legacy capabilities endpoint."); }
            if (endpoints.isEmpty()) {
                Document capabilities = transport.call(endpoint, DEVICE + "/GetCapabilities", "<tds:GetCapabilities xmlns:tds=\"" + DEVICE + "\"><tds:Category>Media</tds:Category></tds:GetCapabilities>");
                String address = OnvifXml.text(capabilities, "string(//*[local-name()='Capabilities']/*[local-name()='Media']/*[local-name()='XAddr'])");
                if (!address.isEmpty()) endpoints.add(new ServiceEndpoint(MEDIA1, trustedEndpoint(endpoint, address)));
            }
            if (endpoints.isEmpty()) throw new ApiException(HttpStatus.BAD_GATEWAY, "ONVIF_MEDIA_UNAVAILABLE", "The device did not advertise an ONVIF media service.");
            endpoints.sort(java.util.Comparator.comparing(service -> !service.namespace.equals(MEDIA2)));
            List<Profile> profiles = null;
            ApiException lastError = null;
            for (ServiceEndpoint service : endpoints) {
                try { profiles = readProfiles(transport, service, warnings); if (!profiles.isEmpty()) break; }
                catch (ApiException e) { lastError = e; }
            }
            if (profiles == null || profiles.isEmpty()) {
                if (lastError != null) throw lastError;
                throw new ApiException(HttpStatus.BAD_GATEWAY, "ONVIF_NO_PROFILES", "No playable RTSP profiles were returned by this device.");
            }
            String manufacturer = "", model = "";
            try {
                Document info = transport.call(endpoint, DEVICE + "/GetDeviceInformation", "<tds:GetDeviceInformation xmlns:tds=\"" + DEVICE + "\"/>");
                manufacturer = shortText(OnvifXml.text(info, "string(//*[local-name()='Manufacturer'])"), 160);
                model = shortText(OnvifXml.text(info, "string(//*[local-name()='Model'])"), 160);
            } catch (ApiException ignored) { }
            return new ProfilesResult(manufacturer, model, profiles, warnings);
        } finally { operations.release(); }
    }

    private List<Profile> readProfiles(SoapTransport transport, ServiceEndpoint service, List<String> warnings) {
        boolean media2 = service.namespace.equals(MEDIA2);
        String ns = service.namespace;
        String request = "<tr:GetProfiles xmlns:tr=\"" + ns + "\">" + (media2 ? "<tr:Type>All</tr:Type>" : "") + "</tr:GetProfiles>";
        Document document = transport.call(service.uri, ns + "/GetProfiles", request);
        NodeList nodes = OnvifXml.nodes(document, "//*[local-name()='GetProfilesResponse']/*[local-name()='Profiles']");
        List<Profile> profiles = new ArrayList<>();
        if (nodes.getLength() > 64) throw ApiException.badRequest("The device returned more than 64 media profiles; use its RTSP URL directly.");
        for (int i = 0; i < nodes.getLength(); i++) {
            Node profile = nodes.item(i);
            Node tokenAttribute = profile.getAttributes().getNamedItem("token");
            if (tokenAttribute == null) continue;
            String token = tokenAttribute.getNodeValue();
            if (token.length() > 256) continue;
            String body = media2
                    ? "<tr:GetStreamUri xmlns:tr=\"" + ns + "\"><tr:Protocol>RTSP</tr:Protocol><tr:ProfileToken>" + OnvifXml.escape(token) + "</tr:ProfileToken></tr:GetStreamUri>"
                    : "<tr:GetStreamUri xmlns:tr=\"" + ns + "\" xmlns:tt=\"http://www.onvif.org/ver10/schema\"><tr:StreamSetup><tt:Stream>RTP-Unicast</tt:Stream><tt:Transport><tt:Protocol>RTSP</tt:Protocol></tt:Transport></tr:StreamSetup><tr:ProfileToken>" + OnvifXml.escape(token) + "</tr:ProfileToken></tr:GetStreamUri>";
            try {
                Document uriDocument = transport.call(service.uri, ns + "/GetStreamUri", body);
                String rtsp = NetworkTargets.stripUserInfo(OnvifXml.text(uriDocument, "string(//*[local-name()='GetStreamUriResponse']//*[local-name()='Uri'])"));
                NetworkTargets.validate(rtsp, Set.of("rtsp", "rtsps"), true);
                profiles.add(new Profile(token, shortText(OnvifXml.text(profile, "string(./*[local-name()='Name'])"), 160), rtsp, optionalNumber(profile, "Width"), optionalNumber(profile, "Height")));
            } catch (ApiException e) { warnings.add("A device profile could not provide a playable RTSP stream."); }
        }
        return profiles;
    }

    private static URI trustedEndpoint(URI device, String address) {
        URI target = NetworkTargets.http(address);
        try {
            Set<InetAddress> sourceAddresses = new java.util.HashSet<>(java.util.Arrays.asList(InetAddress.getAllByName(device.getHost())));
            boolean sameHost = java.util.Arrays.stream(InetAddress.getAllByName(target.getHost())).anyMatch(sourceAddresses::contains);
            if (!sameHost) throw ApiException.badRequest("The camera advertised a media service on another host. Add that device directly to avoid forwarding credentials to an unrelated server.");
        } catch (java.net.UnknownHostException e) { throw ApiException.badRequest("The camera advertised an unresolvable media service."); }
        return target;
    }
    private static int number(Node node, String name) { return Integer.parseInt(OnvifXml.text(node, "string(.//*[local-name()='" + name + "'])")); }
    private static Integer optionalNumber(Node node, String name) { try { return number(node, name); } catch (Exception e) { return null; } }
    private static String shortText(String text, int max) { return text.length() <= max ? text : text.substring(0, max); }
    private static List<String> words(String text) { return text.isBlank() ? List.of() : List.of(text.trim().split("\\s+")); }
    private void acquire() { if (!operations.tryAcquire()) throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "ONVIF_BUSY", "Several discovery operations are already running. Try again shortly."); }
    private record ServiceEndpoint(String namespace, URI uri) { }
    public record DiscoveredDevice(String endpoint, String name, List<String> addresses, List<String> scopes) { }
    public record DiscoveryResult(List<DiscoveredDevice> devices, List<String> warnings) { }
    public record ProfilesRequest(String endpoint, String username, String password) { }
    public record Profile(String token, String name, String rtspUrl, Integer width, Integer height) { }
    public record ProfilesResult(String manufacturer, String model, List<Profile> profiles, List<String> warnings) { }
}
