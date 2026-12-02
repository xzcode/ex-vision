package io.exvision.auth;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

@Component
@Order(-100)
public class AuthFilter implements WebFilter {
    private final AuthService auth;
    private final String publicOrigin;
    public AuthFilter(AuthService auth, @Value("${vision.public-url:}") String publicUrl) {
        this.auth = auth;
        this.publicOrigin = publicUrl.isBlank() ? "" : origin(URI.create(publicUrl));
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        String path = exchange.getRequest().getPath().value();
        exchange.getResponse().getHeaders().set("X-Content-Type-Options", "nosniff");
        exchange.getResponse().getHeaders().set("Referrer-Policy", "no-referrer");
        exchange.getResponse().getHeaders().set("X-Frame-Options", "SAMEORIGIN");
        if (!path.startsWith("/api/")) return chain.filter(exchange);
        exchange.getResponse().getHeaders().set("Cache-Control", "no-store");
        HttpMethod method = exchange.getRequest().getMethod();
        boolean safe = HttpMethod.GET.equals(method) || HttpMethod.HEAD.equals(method);
        if (!safe) {
            if (!"1".equals(exchange.getRequest().getHeaders().getFirst("X-EX-Vision"))) return reject(exchange, HttpStatus.FORBIDDEN, "CSRF_HEADER_REQUIRED", "The request is missing its application security header.");
            String suppliedOrigin = exchange.getRequest().getHeaders().getOrigin();
            if (suppliedOrigin != null) {
                String expected = publicOrigin.isEmpty() ? origin(exchange.getRequest().getURI()) : publicOrigin;
                if (!expected.equalsIgnoreCase(suppliedOrigin)) return reject(exchange, HttpStatus.FORBIDDEN, "ORIGIN_REJECTED", "The request origin is not allowed.");
            }
        }
        boolean publicRoute = HttpMethod.GET.equals(method) && path.equals("/api/auth/status")
                || HttpMethod.POST.equals(method) && Set.of("/api/auth/login", "/api/auth/setup").contains(path);
        if (publicRoute) return chain.filter(exchange);
        return Mono.fromCallable(() -> auth.authenticate(AuthController.cookie(exchange))).subscribeOn(Schedulers.boundedElastic()).flatMap(username -> {
            if (username.isEmpty()) return reject(exchange, HttpStatus.UNAUTHORIZED, "AUTHENTICATION_REQUIRED", "Sign in to access this server.");
            exchange.getAttributes().put("vision.username", username.get());
            return chain.filter(exchange);
        });
    }
    private static String origin(URI uri) {
        String scheme = uri.getScheme();
        int port = uri.getPort();
        return scheme + "://" + uri.getHost() + ((port == -1 || port == 80 && "http".equals(scheme) || port == 443 && "https".equals(scheme)) ? "" : ":" + port);
    }
    private Mono<Void> reject(ServerWebExchange exchange, HttpStatus status, String code, String message) {
        exchange.getResponse().setStatusCode(status);
        exchange.getResponse().getHeaders().setContentType(MediaType.APPLICATION_JSON);
        byte[] bytes = ("{\"code\":\"" + code + "\",\"message\":\"" + message + "\"}").getBytes(StandardCharsets.UTF_8);
        return exchange.getResponse().writeWith(Mono.just(exchange.getResponse().bufferFactory().wrap(bytes)));
    }
}
