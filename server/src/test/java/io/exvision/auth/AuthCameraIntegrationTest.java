package io.exvision.auth;

import io.exvision.camera.CameraService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.autoconfigure.web.reactive.AutoConfigureWebTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;
import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(classes = AuthCameraIntegrationTest.TestApp.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureWebTestClient
class AuthCameraIntegrationTest {
    static final String SETUP_TOKEN = "integration-test-bootstrap-token-0123456789";
    static final Path DATA;
    static { try { DATA = Files.createTempDirectory("vision-auth-test-"); } catch (Exception e) { throw new ExceptionInInitializerError(e); } }
    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("vision.data-dir", () -> DATA.toString());
        registry.add("vision.setup-token", () -> SETUP_TOKEN);
        registry.add("spring.datasource.url", () -> "jdbc:h2:mem:auth-contract;MODE=PostgreSQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE");
    }
    @Autowired WebTestClient client;
    @Autowired JdbcTemplate jdbc;
    @Autowired CameraService cameras;

    @Test
    void protectsSetupSessionsCredentialsAndCameraMutations() {
        client.get().uri("/api/cameras").exchange().expectStatus().isUnauthorized();
        client.get().uri("/api/alarms").exchange().expectStatus().isUnauthorized();
        client.post().uri("/api/cameras/unknown/talk/start").header("X-EX-Vision","1").exchange().expectStatus().isUnauthorized();
        client.get().uri("/api/auth/status").exchange().expectStatus().isOk().expectBody().jsonPath("$.setupRequired").isEqualTo(true);
        var setup = Map.of("username", "operator", "password", "a-long-test-password", "setupToken", SETUP_TOKEN);
        client.post().uri("/api/auth/setup").bodyValue(setup).exchange().expectStatus().isForbidden();
        client.post().uri("/api/auth/setup").header("X-EX-Vision", "1").bodyValue(Map.of("username", "operator", "password", "a-long-test-password", "setupToken", "incorrect-token")).exchange().expectStatus().isForbidden();
        var response = client.post().uri("/api/auth/setup").header("X-EX-Vision", "1").bodyValue(setup).exchange().expectStatus().isOk().expectBody().returnResult();
        var session = response.getResponseCookies().getFirst(AuthService.COOKIE);
        assertThat(session).isNotNull();
        assertThat(session.isHttpOnly()).isTrue();
        assertThat(session.getSameSite()).isEqualTo("Strict");
        String token = session.getValue();
        assertThat(jdbc.queryForObject("SELECT token_hash FROM vision_session", String.class)).doesNotContain(token);
        client.get().uri("/api/auth/status").cookie(AuthService.COOKIE, token).exchange().expectStatus().isOk().expectBody().jsonPath("$.authenticated").isEqualTo(true);
        client.post().uri("/api/auth/setup").header("X-EX-Vision", "1").bodyValue(setup).exchange().expectStatus().isEqualTo(409);
        Map<String, Object> camera = Map.of("name", "Front entrance", "rtspUrl", "rtsp://127.0.0.1:8554/camera", "username", "camera-account", "password", "cam-secret-123", "enabled", true);
        client.post().uri("/api/cameras").cookie(AuthService.COOKIE, token).header("X-EX-Vision", "1").header("Origin", "https://untrusted.invalid").bodyValue(camera).exchange().expectStatus().isForbidden();
        var cameraResponse = client.post().uri("/api/cameras").cookie(AuthService.COOKIE, token).header("X-EX-Vision", "1").bodyValue(camera).exchange().expectStatus().isCreated().expectBody().jsonPath("$.hasPassword").isEqualTo(true).returnResult();
        String json = new String(cameraResponse.getResponseBody(), java.nio.charset.StandardCharsets.UTF_8);
        assertThat(json).doesNotContain("cam-secret-123", "password_cipher");
        String stored = jdbc.queryForObject("SELECT password_cipher FROM vision_camera", String.class);
        assertThat(stored).startsWith("v1.").doesNotContain("cam-secret-123");
        var saved = cameras.list().getFirst();
        client.get().uri("/api/cameras/"+saved.id()+"/control/capabilities").cookie(AuthService.COOKIE,token).exchange().expectStatus().isOk().expectBody().jsonPath("$.onvif").isEqualTo(false);
        client.get().uri("/api/cameras/"+saved.id()+"/alarm-rule").cookie(AuthService.COOKIE,token).exchange().expectStatus().isOk().expectBody().jsonPath("$.enabled").isEqualTo(false);
        client.put().uri("/api/cameras/"+saved.id()+"/alarm-rule").cookie(AuthService.COOKIE,token).header("X-EX-Vision","1").bodyValue(Map.of("enabled",true,"motion",true,"cooldownSeconds",30)).exchange().expectStatus().isBadRequest();
        client.get().uri("/api/alarms").cookie(AuthService.COOKIE,token).exchange().expectStatus().isOk().expectBody().json("[]");

        assertThat(cameras.sourceUrl(saved.id(), false)).isEqualTo("rtsp://camera-account:cam-secret-123@127.0.0.1:8554/camera");
        client.post().uri("/api/cameras").cookie(AuthService.COOKIE, token).header("X-EX-Vision", "1").bodyValue(Map.of("name", "Unsafe", "rtspUrl", "rtsp://embedded:secret@127.0.0.1/test")).exchange().expectStatus().isBadRequest();
        client.post().uri("/api/auth/logout").cookie(AuthService.COOKIE, token).header("X-EX-Vision", "1").exchange().expectStatus().isNoContent();
        client.get().uri("/api/cameras").cookie(AuthService.COOKIE, token).exchange().expectStatus().isUnauthorized();
        client.post().uri("/api/auth/login").header("X-EX-Vision", "1").bodyValue(Map.of("username", "operator", "password", "wrong-password")).exchange().expectStatus().isUnauthorized();
        client.post().uri("/api/auth/login").header("X-EX-Vision", "1").bodyValue(Map.of("username", "operator", "password", "a-long-test-password")).exchange().expectStatus().isOk();
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration
    @ComponentScan(basePackages = {"io.exvision.auth", "io.exvision.camera", "io.exvision.common", "io.exvision.onvif", "io.exvision.alarm", "io.exvision.talk"})
    static class TestApp { }
}
