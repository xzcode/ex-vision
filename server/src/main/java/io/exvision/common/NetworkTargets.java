package io.exvision.common;

import java.net.InetAddress;
import java.net.URI;
import java.util.Set;

/** Camera targets intentionally include private networks; metadata/link-local/multicast endpoints do not. */
public final class NetworkTargets {
    private NetworkTargets() { }

    public static URI validate(String value, Set<String> schemes, boolean resolve) {
        try {
            if (value == null || value.length() > 4096 || value.chars().anyMatch(c -> c < 32)) throw new IllegalArgumentException();
            URI uri = URI.create(value.trim());
            if (uri.getScheme() == null || !schemes.contains(uri.getScheme().toLowerCase(java.util.Locale.ROOT)) || uri.getHost() == null || uri.getRawUserInfo() != null || uri.getFragment() != null || uri.getPort() == 0 || uri.getPort() < -1 || uri.getPort() > 65535) throw new IllegalArgumentException();
            if (uri.getRawQuery() != null) {
                for (String parameter : uri.getRawQuery().split("&")) {
                    String key = java.net.URLDecoder.decode(parameter.split("=", 2)[0], java.nio.charset.StandardCharsets.UTF_8).toLowerCase(java.util.Locale.ROOT);
                    if (Set.of("password", "passwd", "pwd", "token", "access_token", "authorization", "auth", "credential", "secret").contains(key)) throw new IllegalArgumentException();
                }
            }
            String host = uri.getHost().replace("[", "").replace("]", "");
            if (host.equalsIgnoreCase("metadata.google.internal") || host.equals("169.254.169.254") || host.equals("100.100.100.200") || host.equals("fd00:ec2::254")) throw new IllegalArgumentException();
            if (resolve) {
                InetAddress[] addresses = InetAddress.getAllByName(host);
                if (addresses.length == 0) throw new IllegalArgumentException();
                for (InetAddress address : addresses) {
                    if (address.isAnyLocalAddress() || address.isMulticastAddress() || address.isLinkLocalAddress() || address.getHostAddress().startsWith("169.254.") || address.getHostAddress().equals("100.100.100.200")) throw new IllegalArgumentException();
                }
            }
            return uri;
        } catch (Exception e) {
            throw ApiException.badRequest("Invalid camera endpoint. Use a direct RTSP/HTTP address without embedded credentials, secret query parameters or fragments; link-local, metadata and multicast targets are blocked.");
        }
    }

    public static URI http(String value) { return validate(value, Set.of("http", "https"), true); }

    public static String stripUserInfo(String value) {
        try {
            URI uri = URI.create(value);
            if (uri.getRawUserInfo() == null) return uri.toASCIIString();
            String authority = uri.getRawAuthority();
            return uri.getScheme() + "://" + authority.substring(authority.lastIndexOf('@') + 1)
                    + (uri.getRawPath() == null ? "" : uri.getRawPath())
                    + (uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery());
        } catch (Exception e) { throw ApiException.badRequest("Invalid stream URI returned by the device."); }
    }
}
