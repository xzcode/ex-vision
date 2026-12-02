package io.exvision.mobile;

import org.junit.Test;
import static org.junit.Assert.*;

public class ServerOriginTest {
    @Test public void rejectsAmbiguousOrCredentialBearingAddresses() {
        for (String input : new String[]{"javascript:alert(1)","file:///etc/passwd","https://a:b@nvr.example", "https://nvr.example?password=x", "https://nvr.example/#live", "https://nvr.example/path", "https://nvr.example:0", "https://nvr.example:65536", "https://nvr.example\\@evil.test", "https://nvr.example\n", "https://nvr.example./"}) {
            try { ServerOrigin.parse(input, true); fail(input); } catch (IllegalArgumentException expected) { }
        }
    }
    @Test public void permitsOnlyExplicitPrivateHttpWithoutDnsTrust() {
        for (String input : new String[]{"http://10.2.3.4:8090", "http://172.31.2.3", "http://192.168.4.2", "http://127.0.0.1", "http://[fd12::5]", "http://[::1]"}) {
            assertNotNull(ServerOrigin.parse(input, true));
            try { ServerOrigin.parse(input, false); fail(input); } catch (IllegalArgumentException expected) { }
        }
        for (String input : new String[]{"http://example.com", "http://nvr.local", "http://192.168.0.1.evil.test", "http://172.32.0.1", "http://169.254.169.254", "http://2130706433", "http://127.01.0.1", "http://[::ffff:192.168.1.2]", "http://[fe80::1%25en0]"}) {
            try { ServerOrigin.parse(input, true); fail(input); } catch (IllegalArgumentException expected) { }
        }
    }
    @Test public void permissionsAndNavigationsAreBoundToExactOrigin() {
        ServerOrigin origin = ServerOrigin.parse("HTTPS://NVR.Example:443/", false);
        assertEquals("https://nvr.example", origin.origin);
        assertTrue(origin.matches("https://nvr.example/api/recordings/123?ticket=opaque#fragment"));
        assertTrue(ServerOrigin.parse("https://[fd12:0:0:0:0:0:0:5]", false).matches("https://[fd12::5]/api"));
        for (String input : new String[]{"https://nvr.example.evil.test/", "https://nvr.example:8443", "http://nvr.example", "https://user@nvr.example", "data:text/html,hello", "blob:https://nvr.example/x"}) assertFalse(input, origin.matches(input));
    }
}
