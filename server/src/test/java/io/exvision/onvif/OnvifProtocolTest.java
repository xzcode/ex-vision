package io.exvision.onvif;

import com.sun.net.httpserver.HttpServer;
import io.exvision.common.ApiException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class OnvifProtocolTest {
    @Test
    void discoversEndpointsAndRejectsExternalEntities() {
        String reply = "<Envelope><Header><RelatesTo>uuid:probe</RelatesTo></Header><Body><ProbeMatches><ProbeMatch><XAddrs>http://192.168.10.2/onvif/device_service</XAddrs><Scopes>onvif://www.onvif.org/name/Front%20Gate</Scopes></ProbeMatch></ProbeMatches></Body></Envelope>";
        var devices = OnvifService.parseDiscovery(reply, "uuid:probe");
        assertThat(devices).hasSize(1);
        assertThat(devices.getFirst().name()).isEqualTo("Front Gate");
        assertThat(OnvifService.parseDiscovery(reply, "uuid:other")).isEmpty();
        assertThatThrownBy(() -> OnvifXml.parse("<!DOCTYPE x [<!ENTITY e SYSTEM 'file:///etc/passwd'>]><x>&e;</x>")).isInstanceOf(ApiException.class);
    }

    @Test
    void negotiatesMedia2UsingAdvertisedEndpointAndStripsReturnedCredentials() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        List<String> requests = new CopyOnWriteArrayList<>();
        int port = server.getAddress().getPort();
        server.createContext("/device", exchange -> {
            String request = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            requests.add(request);
            String body;
            if (request.contains("GetSystemDateAndTime")) body = "<GetSystemDateAndTimeResponse/>";
            else if (request.contains("GetServices")) body = "<GetServicesResponse><Service><Namespace>http://www.onvif.org/ver20/media/wsdl</Namespace><XAddr>http://127.0.0.1:" + port + "/actual-media2</XAddr></Service></GetServicesResponse>";
            else body = "<GetDeviceInformationResponse><Manufacturer>Test Camera</Manufacturer><Model>M2</Model></GetDeviceInformationResponse>";
            respond(exchange, body);
        });
        server.createContext("/actual-media2", exchange -> {
            String request = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            requests.add(request);
            String body = request.contains("GetProfiles")
                    ? "<GetProfilesResponse><Profiles token=\"main&amp;1\"><Name>Main profile</Name><Configurations><VideoEncoder><Resolution><Width>1920</Width><Height>1080</Height></Resolution></VideoEncoder></Configurations></Profiles></GetProfilesResponse>"
                    : "<GetStreamUriResponse><Uri>rtsp://secret-user:secret-password@127.0.0.1:8554/main</Uri></GetStreamUriResponse>";
            respond(exchange, body);
        });
        server.start();
        try {
            var result = new OnvifService().profiles(new OnvifService.ProfilesRequest("http://127.0.0.1:" + port + "/device", "onvif-user", "onvif-password"));
            assertThat(result.profiles()).hasSize(1);
            assertThat(result.profiles().getFirst().rtspUrl()).isEqualTo("rtsp://127.0.0.1:8554/main");
            assertThat(result.profiles().getFirst().width()).isEqualTo(1920);
            assertThat(result.manufacturer()).isEqualTo("Test Camera");
            assertThat(requests).anyMatch(text -> text.contains("<tr:Type>All</tr:Type>"));
            assertThat(requests).anyMatch(text -> text.contains("<tr:Protocol>RTSP</tr:Protocol>") && text.contains("main&amp;1"));
            assertThat(requests).noneMatch(text -> text.contains("onvif-password"));
        } finally { server.stop(0); }
    }

    @Test
    void suppliesValidWsSecurityAndHttpDigestAfterChallenge() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        java.util.concurrent.atomic.AtomicBoolean verified = new java.util.concurrent.atomic.AtomicBoolean(false);
        server.createContext("/digest", exchange -> {
            try {
                String request = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                var xml = OnvifXml.parse(request);
                String created = OnvifXml.text(xml, "string(//*[local-name()='Created'])");
                byte[] nonce = java.util.Base64.getDecoder().decode(OnvifXml.text(xml, "string(//*[local-name()='Nonce'])"));
                var digest = java.security.MessageDigest.getInstance("SHA-1");
                digest.update(nonce); digest.update(created.getBytes(StandardCharsets.UTF_8)); digest.update("camera-password".getBytes(StandardCharsets.UTF_8));
                assertThat(OnvifXml.text(xml, "string(//*[local-name()='Password'])")).isEqualTo(java.util.Base64.getEncoder().encodeToString(digest.digest()));
                String auth = exchange.getRequestHeaders().getFirst("Authorization");
                if (auth == null) {
                    exchange.getResponseHeaders().set("WWW-Authenticate", "Digest realm=\"camera\", nonce=\"testnonce\", algorithm=SHA-256, qop=\"auth\"");
                    exchange.sendResponseHeaders(401, -1); exchange.close(); return;
                }
                java.util.Map<String, String> fields = new java.util.HashMap<>();
                var matcher = java.util.regex.Pattern.compile("([a-zA-Z]+)=(?:\"([^\"]*)\"|([^, ]+))").matcher(auth);
                while (matcher.find()) fields.put(matcher.group(1), matcher.group(2) == null ? matcher.group(3) : matcher.group(2));
                String ha1 = sha256("camera-user:camera:camera-password");
                String ha2 = sha256("POST:/digest");
                assertThat(fields.get("response")).isEqualTo(sha256(ha1 + ":testnonce:00000001:" + fields.get("cnonce") + ":auth:" + ha2));
                verified.set(true);
                respond(exchange, "<Response/>");
            } catch (Throwable e) { exchange.sendResponseHeaders(403, -1); exchange.close(); }
        });
        server.start();
        try {
            new SoapTransport("camera-user", "camera-password").call(java.net.URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/digest"), "urn:test", "<Request/>");
            assertThat(verified.get()).isTrue();
        } finally { server.stop(0); }
    }

    @Test
    void fallsBackToLegacyCapabilitiesAndMedia1() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        int port = server.getAddress().getPort();
        List<String> mediaRequests = new CopyOnWriteArrayList<>();
        server.createContext("/device", exchange -> {
            String request = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            if (request.contains("GetServices")) { exchange.sendResponseHeaders(500, -1); exchange.close(); return; }
            String body = request.contains("GetCapabilities") ? "<GetCapabilitiesResponse><Capabilities><Media><XAddr>http://127.0.0.1:" + port + "/legacy</XAddr></Media></Capabilities></GetCapabilitiesResponse>" : "<Response/>";
            respond(exchange, body);
        });
        server.createContext("/legacy", exchange -> {
            String request = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            mediaRequests.add(request);
            respond(exchange, request.contains("GetProfiles") ? "<GetProfilesResponse><Profiles token=\"legacy\"><Name>Legacy camera</Name><VideoEncoderConfiguration><Resolution><Width>640</Width><Height>480</Height></Resolution></VideoEncoderConfiguration></Profiles></GetProfilesResponse>" : "<GetStreamUriResponse><MediaUri><Uri>rtsp://127.0.0.1:8554/legacy</Uri></MediaUri></GetStreamUriResponse>");
        });
        server.start();
        try {
            var result = new OnvifService().profiles(new OnvifService.ProfilesRequest("http://127.0.0.1:" + port + "/device", "", ""));
            assertThat(result.profiles()).hasSize(1);
            assertThat(result.profiles().getFirst().rtspUrl()).endsWith("/legacy");
            assertThat(mediaRequests).anyMatch(request -> request.contains("<tt:Stream>RTP-Unicast</tt:Stream>") && request.contains("<tt:Protocol>RTSP</tt:Protocol>"));
        } finally { server.stop(0); }
    }
    private static String sha256(String text) throws Exception {
        return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
    }
    private static void respond(com.sun.net.httpserver.HttpExchange exchange, String body) throws java.io.IOException {
        byte[] xml = ("<s:Envelope xmlns:s=\"http://www.w3.org/2003/05/soap-envelope\"><s:Body>" + body + "</s:Body></s:Envelope>").getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/soap+xml");
        exchange.sendResponseHeaders(200, xml.length);
        try (var output = exchange.getResponseBody()) { output.write(xml); }
    }
}
