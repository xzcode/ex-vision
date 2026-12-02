package io.exvision.camera;

import io.exvision.common.ApiException;
import io.exvision.common.NetworkTargets;
import io.exvision.common.SecretStore;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class CameraService {
    private final JdbcTemplate jdbc;
    private final SecretStore secrets;
    public CameraService(JdbcTemplate jdbc, SecretStore secrets) { this.jdbc = jdbc; this.secrets = secrets; }

    public List<Camera> list() {
        return jdbc.query("SELECT * FROM vision_camera ORDER BY group_name,name,id", (rs, row) -> map(rs));
    }
    public Camera get(String id) {
        return jdbc.query("SELECT * FROM vision_camera WHERE id=?", (rs, row) -> map(rs), id).stream().findFirst().orElseThrow(() -> ApiException.notFound("Camera not found."));
    }
    @Transactional
    public Camera create(CameraRequest request) {
        Validated validated = validate(request, null);
        String id = UUID.randomUUID().toString();
        Instant now = Instant.now();
        jdbc.update("INSERT INTO vision_camera(id,name,group_name,rtsp_url,sub_stream_url,onvif_url,username,password_cipher,enabled,recording_mode,retention_days,timezone,schedule_start,schedule_end,schedule_days,created_at,updated_at) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                id, validated.name, validated.group, validated.mainUrl, validated.subUrl, validated.onvifUrl, validated.username,
                secrets.encrypt(validated.password), validated.enabled, validated.mode, validated.retention, validated.timezone,
                validated.start, validated.end, validated.days, now.toString(), now.toString());
        return get(id);
    }
    @Transactional
    public Camera update(String id, CameraRequest request) {
        Camera before = get(id);
        Validated validated = validate(request, before);
        String stored = jdbc.queryForObject("SELECT password_cipher FROM vision_camera WHERE id=?", String.class, id);
        String password = validated.password.isEmpty() ? stored : secrets.encrypt(validated.password);
        jdbc.update("UPDATE vision_camera SET name=?,group_name=?,rtsp_url=?,sub_stream_url=?,onvif_url=?,username=?,password_cipher=?,enabled=?,recording_mode=?,retention_days=?,timezone=?,schedule_start=?,schedule_end=?,schedule_days=?,updated_at=? WHERE id=?",
                validated.name, validated.group, validated.mainUrl, validated.subUrl, validated.onvifUrl, validated.username,
                password, validated.enabled, validated.mode, validated.retention, validated.timezone, validated.start,
                validated.end, validated.days, Instant.now().toString(), id);
        return get(id);
    }
    @Transactional
    public void delete(String id) {
        if (jdbc.update("DELETE FROM vision_camera WHERE id=?", id) == 0) throw ApiException.notFound("Camera not found.");
        jdbc.update("DELETE FROM vision_alarm_rule WHERE camera_id=?", id);
    }

    /** Retire an internally managed source without overwriting a concurrent user edit. */
    @Transactional
    public boolean retireOwnedSource(String id, String expectedSource, boolean remove) {
        if (remove) {
            int deleted = jdbc.update("DELETE FROM vision_camera WHERE id=? AND rtsp_url=?", id, expectedSource);
            if (deleted > 0) jdbc.update("DELETE FROM vision_alarm_rule WHERE camera_id=?", id);
            return deleted > 0;
        }
        return jdbc.update("UPDATE vision_camera SET enabled=false,updated_at=? WHERE id=? AND rtsp_url=?",
                Instant.now().toString(), id, expectedSource) > 0;
    }

    /** Internal only: returned URL contains decrypted credentials and must never be logged or returned to clients. */
    public String sourceUrl(String id, boolean sub) {
        Camera camera = get(id);
        String value = sub && !camera.subStreamUrl().isBlank() ? camera.subStreamUrl() : camera.rtspUrl();
        URI uri = NetworkTargets.validate(value, Set.of("rtsp", "rtsps"), true);
        if (camera.username().isEmpty()) return value;
        String cipher = jdbc.queryForObject("SELECT password_cipher FROM vision_camera WHERE id=?", String.class, id);
        String user = percent(camera.username());
        String pass = percent(secrets.decrypt(cipher));
        return uri.getScheme() + "://" + user + ":" + pass + "@" + uri.getRawAuthority()
                + (uri.getRawPath() == null ? "" : uri.getRawPath())
                + (uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery());
    }

    /** Internal ONVIF credential access. Never expose this value through a controller or logs. */
    public String onvifPassword(String id) {
        get(id);
        return secrets.decrypt(jdbc.queryForObject("SELECT password_cipher FROM vision_camera WHERE id=?", String.class, id));
    }

    private static String percent(String text) { return URLEncoder.encode(text, StandardCharsets.UTF_8).replace("+", "%20"); }

    private Validated validate(CameraRequest request, Camera before) {
        if (request == null) throw ApiException.badRequest("Camera details are required.");
        String name = required(request.name(), "Camera name", 160);
        String group = empty(request.groupName()).isEmpty() ? "Default" : required(request.groupName(), "Group", 160);
        String main = required(request.rtspUrl(), "RTSP URL", 4096);
        NetworkTargets.validate(main, Set.of("rtsp", "rtsps"), true);
        String sub = empty(request.subStreamUrl());
        if (!sub.isEmpty()) NetworkTargets.validate(sub, Set.of("rtsp", "rtsps"), true);
        String onvif = empty(request.onvifUrl());
        if (!onvif.isEmpty()) NetworkTargets.http(onvif);
        String username = empty(request.username());
        if (username.length() > 256 || username.chars().anyMatch(c -> c < 32)) throw ApiException.badRequest("Camera username is invalid.");
        String password = request.password() == null ? "" : request.password();
        if (password.length() > 1024 || password.indexOf('\0') >= 0) throw ApiException.badRequest("Camera password is invalid.");
        String mode = request.recordingMode() == null ? (before == null ? "CONTINUOUS" : before.recordingMode()) : request.recordingMode();
        if (!Set.of("OFF", "CONTINUOUS", "SCHEDULED").contains(mode)) throw ApiException.badRequest("Unknown recording mode.");
        int retention = request.retentionDays() == null ? (before == null ? 30 : before.retentionDays()) : request.retentionDays();
        if (retention < 1 || retention > 36500) throw ApiException.badRequest("Retention must be 1–36500 days.");
        String timezone = empty(request.timezone()).isEmpty() ? "UTC" : request.timezone();
        try { ZoneId.of(timezone); } catch (Exception e) { throw ApiException.badRequest("Unknown recording timezone."); }
        String start = scheduleTime(request.scheduleStart(), "00:00");
        String end = scheduleTime(request.scheduleEnd(), "23:59");
        List<Integer> days = request.scheduleDays() == null ? List.of(1,2,3,4,5,6,7) : request.scheduleDays();
        if (days.isEmpty() && mode.equals("SCHEDULED")) throw ApiException.badRequest("Select at least one recording day.");
        if (days.stream().anyMatch(day -> day == null || day < 1 || day > 7)) throw ApiException.badRequest("Recording days must use Monday=1 through Sunday=7.");
        String dayString = days.stream().distinct().sorted().map(String::valueOf).collect(Collectors.joining(","));
        boolean enabled = request.enabled() == null ? before == null || before.enabled() : request.enabled();
        return new Validated(name, group, main, sub, onvif, username, password, enabled, mode, retention, timezone, start, end, dayString);
    }
    private static String scheduleTime(String value, String fallback) {
        String result = empty(value).isEmpty() ? fallback : value;
        try { if (!result.matches("\\d{2}:\\d{2}")) throw new IllegalArgumentException(); LocalTime.parse(result); }
        catch (Exception e) { throw ApiException.badRequest("Recording times must use HH:mm."); }
        return result;
    }
    private static String required(String text, String name, int max) {
        String value = empty(text);
        if (value.isEmpty() || value.length() > max || value.chars().anyMatch(c -> c < 32)) throw ApiException.badRequest(name + " is required and exceeds no more than " + max + " characters.");
        return value;
    }
    private static String empty(String text) { return text == null ? "" : text.trim(); }
    private static Camera map(ResultSet rs) throws SQLException {
        String days = rs.getString("schedule_days");
        List<Integer> scheduleDays = days.isEmpty() ? List.of() : Arrays.stream(days.split(",")).map(Integer::parseInt).toList();
        return new Camera(rs.getString("id"), rs.getString("name"), rs.getString("group_name"), rs.getString("rtsp_url"), rs.getString("sub_stream_url"),
                rs.getString("onvif_url"), rs.getString("username"), !rs.getString("password_cipher").isEmpty(), rs.getBoolean("enabled"),
                rs.getString("recording_mode"), rs.getInt("retention_days"), rs.getString("timezone"), rs.getString("schedule_start"), rs.getString("schedule_end"),
                scheduleDays, rs.getBoolean("enabled") ? "UNKNOWN" : "DISABLED", Instant.parse(rs.getString("created_at")), Instant.parse(rs.getString("updated_at")));
    }
    private record Validated(String name, String group, String mainUrl, String subUrl, String onvifUrl, String username, String password,
            boolean enabled, String mode, int retention, String timezone, String start, String end, String days) { }
}
