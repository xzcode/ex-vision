package io.exvision.auth;

import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpCookie;
import org.springframework.http.ResponseCookie;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

@RestController
@RequestMapping("/api/auth")
public class AuthController {
    private final AuthService auth;
    private final boolean secure;
    public AuthController(AuthService auth, @Value("${vision.public-url:}") String publicUrl) {
        this.auth = auth;
        this.secure = publicUrl.startsWith("https://");
    }
    @GetMapping("/status")
    public Mono<Map<String, Object>> status(ServerWebExchange exchange) {
        return Mono.fromCallable(() -> {
            var username = auth.authenticate(cookie(exchange));
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("setupRequired", auth.setupRequired());
            result.put("authenticated", username.isPresent());
            username.ifPresent(value -> result.put("username", value));
            return result;
        }).subscribeOn(Schedulers.boundedElastic());
    }
    @PostMapping("/setup")
    public Mono<Map<String, String>> setup(@RequestBody SetupRequest request, ServerWebExchange exchange) {
        return Mono.fromCallable(() -> attach(auth.setup(request.username(), request.password(), request.setupToken(), clientKey(exchange)), exchange)).subscribeOn(Schedulers.boundedElastic());
    }
    @PostMapping("/login")
    public Mono<Map<String, String>> login(@RequestBody LoginRequest request, ServerWebExchange exchange) {
        return Mono.fromCallable(() -> attach(auth.login(request.username(), request.password(), clientKey(exchange)), exchange)).subscribeOn(Schedulers.boundedElastic());
    }
    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public Mono<Void> logout(ServerWebExchange exchange) {
        return Mono.fromRunnable(() -> {
            auth.logout(cookie(exchange));
            exchange.getResponse().addCookie(ResponseCookie.from(AuthService.COOKIE, "").path("/").httpOnly(true).secure(isSecure(exchange)).sameSite("Strict").maxAge(0).build());
        }).subscribeOn(Schedulers.boundedElastic()).then();
    }
    private Map<String, String> attach(AuthService.Session session, ServerWebExchange exchange) {
        String old = cookie(exchange);
        if (old != null) auth.logout(old);
        exchange.getResponse().addCookie(ResponseCookie.from(AuthService.COOKIE, session.token()).path("/").httpOnly(true).secure(isSecure(exchange)).sameSite("Strict").maxAge(session.duration()).build());
        return Map.of("username", session.username());
    }
    private boolean isSecure(ServerWebExchange exchange) { return secure || "https".equalsIgnoreCase(exchange.getRequest().getURI().getScheme()); }
    public static String cookie(ServerWebExchange exchange) {
        HttpCookie cookie = exchange.getRequest().getCookies().getFirst(AuthService.COOKIE);
        return cookie == null ? null : cookie.getValue();
    }
    private static String clientKey(ServerWebExchange exchange) {
        var address = exchange.getRequest().getRemoteAddress();
        return address == null ? "unknown" : address.getAddress().getHostAddress();
    }
    public record SetupRequest(String username, String password, String setupToken) { }
    public record LoginRequest(String username, String password) { }
}
