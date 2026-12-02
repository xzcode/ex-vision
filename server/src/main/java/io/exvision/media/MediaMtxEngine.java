package io.exvision.media;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;

@Component
public class MediaMtxEngine implements MediaEngine {
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).followRedirects(HttpClient.Redirect.NEVER).build();
    private final MediaSettings settings;
    private final ObjectMapper json;
    private final String authorization;
    public MediaMtxEngine(MediaSettings settings, ObjectMapper json) {
        this.settings = settings; this.json = json;
        this.authorization = "Basic " + Base64.getEncoder().encodeToString(("vision-service:" + settings.secret).getBytes(StandardCharsets.UTF_8));
    }

    @Override public List<Map<String, Object>> paths() { return list("/v3/paths/list"); }
    @Override public List<String> configuredPaths() {
        return list("/v3/config/paths/list").stream().map(v -> String.valueOf(v.get("name"))).toList();
    }
    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> list(String route) {
        List<Map<String, Object>> result = new ArrayList<>();
        int page = 0;
        while (true) {
            Map<String, Object> body = request("GET", route + "?itemsPerPage=100&page=" + page, null, false);
            Object items = body.get("items");
            if (items instanceof List<?> list) for (Object item : list) if (item instanceof Map<?, ?> map) result.add((Map<String, Object>) map);
            int pages = ((Number) body.getOrDefault("pageCount", 1)).intValue();
            if (++page >= pages) break;
        }
        return result;
    }
    @Override public void putPath(String path, Map<String, Object> configuration, boolean exists) {
        validatePath(path);
        request(exists ? "PATCH" : "POST", "/v3/config/paths/" + (exists ? "patch/" : "add/") + path, configuration, false);
    }
    @Override public void deletePath(String path) {
        validatePath(path); request("DELETE", "/v3/config/paths/delete/" + path, null, true);
    }
    private void validatePath(String path) {
        if (!path.matches("cam_[a-f0-9]{32}(_sub)?")) throw new IllegalArgumentException("Invalid managed media path");
    }
    private Map<String, Object> request(String method, String route, Object body, boolean ignoreMissing) {
        try {
            HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(settings.apiUrl + route))
                .timeout(Duration.ofSeconds(5)).header("Authorization", authorization).header("Content-Type", "application/json");
            request.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
            HttpResponse<String> response = client.send(request.build(), HttpResponse.BodyHandlers.ofString());
            if (ignoreMissing && response.statusCode() == 404) return Map.of();
            if (response.statusCode() < 200 || response.statusCode() >= 300)
                throw new MediaUnavailableException("Media engine returned HTTP " + response.statusCode());
            if (response.body().isBlank()) return Map.of();
            if (response.body().length() > 16 * 1024 * 1024) throw new MediaUnavailableException("Media response exceeds allowed size");
            return json.readValue(response.body(), new TypeReference<>() {});
        } catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new MediaUnavailableException("Media request interrupted"); }
        catch (MediaUnavailableException e) { throw e; }
        catch (Exception e) { throw new MediaUnavailableException("Media engine is unavailable; check its address and service credential"); }
    }
    public static class MediaUnavailableException extends RuntimeException {
        public MediaUnavailableException(String message) { super(message); }
    }
}
