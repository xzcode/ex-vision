package io.exvision.onvif;

import io.exvision.common.ApiException;
import io.exvision.common.NetworkTargets;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.w3c.dom.Document;

/** Per-operation client, with redirects disabled so credentials cannot follow a device-supplied redirect. */
final class SoapTransport {
    private static final String WSSE = "http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-wssecurity-secext-1.0.xsd";
    private static final String WSU = "http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-wssecurity-utility-1.0.xsd";
    private static final String TOKEN = "http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-username-token-profile-1.0";
    private static final String SOAP = "http://www.w3.org/2003/05/soap-envelope";
    private static final HttpClient CLIENT = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4)).followRedirects(HttpClient.Redirect.NEVER).build();
    private final String username;
    private final String password;
    private final Instant deadline = Instant.now().plusSeconds(30);
    private String challenge = "";
    private Duration clockOffset = Duration.ZERO;
    private final SecureRandom random = new SecureRandom();
    SoapTransport(String username, String password) { this.username = username; this.password = password; }
    void clockOffset(Duration offset) { this.clockOffset = offset; }
    SoapTransport fresh() { SoapTransport copy = new SoapTransport(username, password); copy.clockOffset(clockOffset); return copy; }

    Document call(URI endpoint, String action, String body) {
        return call(endpoint, action, body, "");
    }

    Document call(URI endpoint, String action, String body, String extraHeaders) {
        NetworkTargets.http(endpoint.toString());
        String envelope = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><s:Envelope xmlns:s=\"" + SOAP + "\"><s:Header>" + securityHeader() + extraHeaders + "</s:Header><s:Body>" + body + "</s:Body></s:Envelope>";
        try {
            Response response = send(endpoint, action, envelope, challenge);
            if (response.status == 401 && !username.isEmpty() && !response.challenge.isEmpty()) {
                challenge = response.challenge;
                response = send(endpoint, action, envelope, challenge);
            }
            if (response.status == 401 || response.status == 403) throw denied();
            if (response.status < 200 || response.status >= 300) throw new ApiException(HttpStatus.BAD_GATEWAY, "ONVIF_HTTP_ERROR", "The camera rejected the ONVIF request (HTTP " + response.status + "). Check the service endpoint and account permissions.");
            Document document = OnvifXml.parse(response.body);
            if (OnvifXml.nodes(document, "//*[local-name()='Fault']").getLength() > 0) {
                String code = OnvifXml.text(document, "string(//*[local-name()='Fault']//*[local-name()='Value'][last()])");
                if (code.contains("Authorized") || code.contains("Security") || code.contains("FailedAuthentication")) throw denied();
                throw new ApiException(HttpStatus.BAD_GATEWAY, "ONVIF_SOAP_FAULT", "The device does not support this ONVIF request or profile.");
            }
            return document;
        } catch (ApiException e) { throw e; }
        catch (java.net.http.HttpTimeoutException e) { throw new ApiException(HttpStatus.GATEWAY_TIMEOUT, "ONVIF_TIMEOUT", "The camera did not respond before the ONVIF timeout."); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "ONVIF_INTERRUPTED", "The ONVIF request was interrupted."); }
        catch (Exception e) { throw new ApiException(HttpStatus.BAD_GATEWAY, "ONVIF_CONNECTION_FAILED", "Could not contact the camera's ONVIF service. Check network access, TLS and endpoint settings."); }
    }

    private Response send(URI endpoint, String action, String body, String challenge) throws Exception {
        long remaining = Duration.between(Instant.now(), deadline).toMillis();
        if (remaining <= 0) throw new java.net.http.HttpTimeoutException("ONVIF operation deadline");
        HttpRequest.Builder request = HttpRequest.newBuilder(endpoint).timeout(Duration.ofMillis(Math.min(5_000, remaining)))
                .header("Content-Type", "application/soap+xml; charset=utf-8; action=\"" + action + "\"")
                .header("SOAPAction", "\"" + action + "\"")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        if (!challenge.isEmpty()) request.header("Authorization", authorization(endpoint, challenge));
        var future = CLIENT.sendAsync(request.build(), ignored -> new LimitedBody());
        HttpResponse<byte[]> response;
        try { response = future.get(Math.min(5_000, remaining), java.util.concurrent.TimeUnit.MILLISECONDS); }
        catch (java.util.concurrent.TimeoutException e) { future.cancel(true); throw new java.net.http.HttpTimeoutException("ONVIF response deadline"); }
        catch (InterruptedException e) { future.cancel(true); throw e; }
        return new Response(response.statusCode(), new String(response.body(), StandardCharsets.UTF_8), response.headers().firstValue("www-authenticate").orElse(""));
    }

    private String securityHeader() {
        if (username.isEmpty()) return "";
        try {
            byte[] nonce = new byte[20]; random.nextBytes(nonce);
            String created = Instant.now().plus(clockOffset).toString();
            MessageDigest sha1 = MessageDigest.getInstance("SHA-1");
            sha1.update(nonce); sha1.update(created.getBytes(StandardCharsets.UTF_8)); sha1.update(password.getBytes(StandardCharsets.UTF_8));
            String digest = Base64.getEncoder().encodeToString(sha1.digest());
            return "<wsse:Security s:mustUnderstand=\"true\" xmlns:wsse=\"" + WSSE + "\" xmlns:wsu=\"" + WSU + "\"><wsse:UsernameToken><wsse:Username>" + OnvifXml.escape(username)
                    + "</wsse:Username><wsse:Password Type=\"" + TOKEN + "#PasswordDigest\">" + digest
                    + "</wsse:Password><wsse:Nonce EncodingType=\"http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-soap-message-security-1.0#Base64Binary\">" + Base64.getEncoder().encodeToString(nonce)
                    + "</wsse:Nonce><wsu:Created>" + created + "</wsu:Created></wsse:UsernameToken></wsse:Security>";
        } catch (Exception e) { throw new IllegalStateException("ONVIF authentication unavailable"); }
    }

    private String authorization(URI endpoint, String challenge) throws Exception {
        if (challenge.regionMatches(true, 0, "Basic", 0, 5)) return "Basic " + Base64.getEncoder().encodeToString((username + ":" + password).getBytes(StandardCharsets.UTF_8));
        if (!challenge.regionMatches(true, 0, "Digest", 0, 6)) throw denied();
        Map<String, String> values = new HashMap<>();
        Matcher matcher = Pattern.compile("([a-zA-Z0-9_-]+)\\s*=\\s*(?:\"((?:\\\\.|[^\"])*)\"|([^,\\s]+))").matcher(challenge.substring(6));
        while (matcher.find()) values.put(matcher.group(1).toLowerCase(Locale.ROOT), matcher.group(2) != null ? matcher.group(2).replace("\\\"", "\"").replace("\\\\", "\\") : matcher.group(3));
        String realm = values.getOrDefault("realm", ""), nonce = values.getOrDefault("nonce", "");
        if (nonce.isEmpty()) throw denied();
        String algorithm = values.getOrDefault("algorithm", "MD5");
        boolean session = algorithm.toLowerCase(Locale.ROOT).endsWith("-sess");
        String jca = session ? algorithm.substring(0, algorithm.length() - 5) : algorithm;
        if (!java.util.Set.of("MD5", "SHA-256", "SHA-512-256").contains(jca.toUpperCase(Locale.ROOT))) throw denied();
        if (jca.equalsIgnoreCase("SHA-512-256")) jca = "SHA-512/256";
        byte[] nonceBytes = new byte[16]; random.nextBytes(nonceBytes);
        String cnonce = HexFormat.of().formatHex(nonceBytes), nc = "00000001";
        String uri = (endpoint.getRawPath().isEmpty() ? "/" : endpoint.getRawPath()) + (endpoint.getRawQuery() == null ? "" : "?" + endpoint.getRawQuery());
        String ha1 = hash(jca, username + ":" + realm + ":" + password);
        if (session) ha1 = hash(jca, ha1 + ":" + nonce + ":" + cnonce);
        String ha2 = hash(jca, "POST:" + uri);
        String qop = values.getOrDefault("qop", "");
        if (!qop.isEmpty() && java.util.Arrays.stream(qop.split(",")).noneMatch(value -> value.trim().equals("auth"))) throw denied();
        String response = hash(jca, ha1 + ":" + nonce + ":" + (qop.isEmpty() ? "" : nc + ":" + cnonce + ":auth:") + ha2);
        return "Digest username=\"" + quoted(username) + "\", realm=\"" + quoted(realm) + "\", nonce=\"" + quoted(nonce) + "\", uri=\"" + quoted(uri)
                + "\", response=\"" + response + "\", algorithm=" + algorithm
                + (qop.isEmpty() ? "" : ", qop=auth, nc=" + nc + ", cnonce=\"" + cnonce + "\"")
                + (values.containsKey("opaque") ? ", opaque=\"" + quoted(values.get("opaque")) + "\"" : "");
    }
    private static String hash(String algorithm, String text) throws Exception { return HexFormat.of().formatHex(MessageDigest.getInstance(algorithm).digest(text.getBytes(StandardCharsets.UTF_8))); }
    private static String quoted(String text) { return text.replace("\\", "\\\\").replace("\"", "\\\""); }
    private static ApiException denied() { return new ApiException(HttpStatus.BAD_GATEWAY, "ONVIF_AUTHENTICATION_FAILED", "The camera rejected ONVIF authentication. Check its username, password, ONVIF permissions and clock synchronization."); }
    private record Response(int status, String body, String challenge) { }

    /** Caps the body while it arrives and completes only after EOF, so timeout covers stalled bodies too. */
    private static final class LimitedBody implements HttpResponse.BodySubscriber<byte[]> {
        private final java.util.concurrent.CompletableFuture<byte[]> completion = new java.util.concurrent.CompletableFuture<>();
        private final java.io.ByteArrayOutputStream buffer = new java.io.ByteArrayOutputStream();
        private java.util.concurrent.Flow.Subscription subscription;
        @Override public java.util.concurrent.CompletionStage<byte[]> getBody() { return completion; }
        @Override public void onSubscribe(java.util.concurrent.Flow.Subscription subscription) { this.subscription = subscription; subscription.request(1); }
        @Override public void onNext(java.util.List<java.nio.ByteBuffer> buffers) {
            for (var bytes : buffers) {
                if ((long) buffer.size() + bytes.remaining() > 2_097_152) {
                    subscription.cancel();
                    completion.completeExceptionally(new java.io.IOException("ONVIF response limit exceeded"));
                    return;
                }
                byte[] chunk = new byte[bytes.remaining()]; bytes.get(chunk); buffer.writeBytes(chunk);
            }
            subscription.request(1);
        }
        @Override public void onError(Throwable error) { completion.completeExceptionally(error); }
        @Override public void onComplete() { completion.complete(buffer.toByteArray()); }
    }
}
