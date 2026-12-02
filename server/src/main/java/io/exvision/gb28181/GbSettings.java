package io.exvision.gb28181;

import io.exvision.common.NetworkTargets;
import java.net.InetAddress;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Disabled until an administrator supplies a private SIP interface and media bridge. */
@Component
public class GbSettings {
    public final boolean enabled;
    public final String bind, advertised, serverId, realm, bridgeApi, bridgeSecret, bridgeRtsp, bridgeUser, bridgePassword;
    public final int port, rtpStart, rtpEnd;
    public GbSettings(@Value("${VISION_GB_ENABLED:false}") boolean enabled,
        @Value("${VISION_GB_BIND:127.0.0.1}") String bind, @Value("${VISION_GB_PORT:5060}") int port,
        @Value("${VISION_GB_ADVERTISED_IP:127.0.0.1}") String advertised,
        @Value("${VISION_GB_SERVER_ID:34020000002000000001}") String serverId,
        @Value("${VISION_GB_REALM:3402000000}") String realm,
        @Value("${VISION_GB_BRIDGE_API:http://127.0.0.1:8088}") String bridgeApi,
        @Value("${VISION_GB_BRIDGE_SECRET:}") String bridgeSecret,
        @Value("${VISION_GB_BRIDGE_RTSP:rtsp://127.0.0.1:8555}") String bridgeRtsp,
        @Value("${VISION_GB_BRIDGE_USER:}") String bridgeUser,
        @Value("${VISION_GB_BRIDGE_PASSWORD:}") String bridgePassword,
        @Value("${VISION_GB_RTP_START:30000}") int rtpStart,
        @Value("${VISION_GB_RTP_END:30199}") int rtpEnd) {
        this.enabled=enabled; this.bind=bind; this.port=port; this.advertised=advertised;
        this.serverId=serverId;this.realm=realm;this.bridgeApi=bridgeApi.replaceAll("/+$","");
        this.bridgeSecret=bridgeSecret;this.bridgeRtsp=bridgeRtsp.replaceAll("/+$","");
        this.bridgeUser=bridgeUser;this.bridgePassword=bridgePassword;this.rtpStart=rtpStart;this.rtpEnd=rtpEnd;
        if (!serverId.matches("[0-9]{20}") || !realm.matches("[0-9]{10,20}") || port<0 || port>65535 || rtpStart<1024 || rtpEnd>65534 || rtpEnd<rtpStart)
            throw new IllegalArgumentException("Invalid GB28181 server identifier, realm or port configuration");
        if (enabled) {
            try { if(!advertised.matches("[0-9.]+") || InetAddress.getByName(advertised).isAnyLocalAddress()) throw new Exception(); }
            catch(Exception e){throw new IllegalArgumentException("GB28181 advertised address must be a routable IPv4 literal");}
            NetworkTargets.http(this.bridgeApi);
            NetworkTargets.validate(this.bridgeRtsp,java.util.Set.of("rtsp","rtsps"),true);
            if(bridgeSecret.length()<24)throw new IllegalArgumentException("VISION_GB_BRIDGE_SECRET must be configured (24+ characters)");
        }
    }
}
