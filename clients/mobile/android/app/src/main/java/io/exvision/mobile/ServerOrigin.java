package io.exvision.mobile;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.util.Locale;

/** Pure Java policy used by every navigation, permission, resource and download entry point. */
public final class ServerOrigin {
    public final String scheme, host, origin;
    public final int port;
    private ServerOrigin(String scheme, String host, int port) {
        this.scheme = scheme; this.host = host; this.port = port;
        String authority = host.contains(":") ? "[" + host + "]" : host;
        this.origin = scheme + "://" + authority + ((port == 443 && scheme.equals("https")) || (port == 80 && scheme.equals("http")) ? "" : ":" + port);
    }
    public static ServerOrigin parse(String value, boolean allowLocalHttp) {
        if (value == null || value.length() > 2048 || value.chars().anyMatch(c -> c < 32 || c == 127)) throw new IllegalArgumentException("Invalid server origin");
        URI uri;
        try { uri = new URI(value.trim()); } catch (Exception e) { throw new IllegalArgumentException("Invalid server origin"); }
        ServerOrigin result = from(uri);
        if (uri.getRawQuery() != null || uri.getRawFragment() != null || !(uri.getRawPath() == null || uri.getRawPath().isEmpty() || uri.getRawPath().equals("/"))) throw new IllegalArgumentException("Enter only the origin; no path, query, credentials or fragment");
        if (!result.scheme.equals("https") && !(allowLocalHttp && localLiteral(result.host))) throw new IllegalArgumentException("HTTPS is required; HTTP needs explicit LAN permission and a private IP address");
        return result;
    }
    private static ServerOrigin from(URI uri) {
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        String host = uri.getHost();
        if ((!scheme.equals("https") && !scheme.equals("http")) || host == null || uri.getRawUserInfo() != null || uri.getRawAuthority().contains("%")) throw new IllegalArgumentException("Invalid server origin");
        host = host.toLowerCase(Locale.ROOT).replace("[", "").replace("]", "");
        if (host.contains(":")) {
            try {
                InetAddress address = InetAddress.getByName(host);
                if (!(address instanceof Inet6Address)) throw new IllegalArgumentException("Use a plain IPv4 address instead of an IPv4-mapped IPv6 address");
                host = address.getHostAddress();
            } catch (java.net.UnknownHostException error) { throw new IllegalArgumentException("Invalid IPv6 address"); }
        }
        int port = uri.getPort() == -1 ? (scheme.equals("https") ? 443 : 80) : uri.getPort();
        if (port < 1 || port > 65535 || host.endsWith(".")) throw new IllegalArgumentException("Invalid server origin");
        return new ServerOrigin(scheme, host, port);
    }
    public boolean matches(String value) {
        try { ServerOrigin other = from(new URI(value)); return scheme.equals(other.scheme) && host.equals(other.host) && port == other.port; }
        catch (Exception e) { return false; }
    }
    static boolean localLiteral(String host) {
        if (host.equals("localhost")) return true;
        if (host.contains(":")) {
            if (!host.matches("[0-9a-fA-F:.]+")) return false;
            try {
                InetAddress ip = InetAddress.getByName(host); // Colon + hex-only input cannot trigger a DNS lookup.
                if (!(ip instanceof Inet6Address)) return false;
                byte[] bytes = ip.getAddress();
                return ip.isLoopbackAddress() || (bytes[0] & 0xfe) == 0xfc;
            } catch (Exception ignored) { return false; }
        }
        String[] parts = host.split("\\.", -1);
        if (parts.length != 4) return false;
        int[] n = new int[4];
        for (int i = 0; i < 4; i++) {
            if (!parts[i].matches("0|[1-9][0-9]{0,2}")) return false;
            n[i] = Integer.parseInt(parts[i]); if (n[i] > 255) return false;
        }
        return n[0] == 10 || n[0] == 127 || (n[0] == 172 && n[1] >= 16 && n[1] <= 31) || (n[0] == 192 && n[1] == 168);
    }
}
