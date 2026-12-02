package io.exvision.auth;

import io.exvision.common.ApiException;
import io.exvision.common.PrivateFiles;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class AuthService {
    public static final String COOKIE = "exvision_session";
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final String setupToken;
    private final Duration sessionDuration;
    private final SecureRandom random = new SecureRandom();
    private final Map<String, Attempt> attempts = new ConcurrentHashMap<>();
    private final String dummyPasswordHash = PasswordHasher.hash("unusable-placeholder-for-constant-time-login");

    public AuthService(JdbcTemplate jdbc, TransactionTemplate transactions,
            @Value("${vision.data-dir:./data}") String dataDir,
            @Value("${vision.setup-token:}") String configuredSetupToken,
            @Value("${vision.session-hours:12}") long sessionHours) throws Exception {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.sessionDuration = Duration.ofHours(Math.max(1, Math.min(168, sessionHours)));
        if (configuredSetupToken != null && !configuredSetupToken.isBlank()) {
            if (configuredSetupToken.length() < 24) throw new IllegalStateException("VISION_SETUP_TOKEN must contain at least 24 characters.");
            setupToken = configuredSetupToken;
        } else {
            Path directory = Path.of(dataDir).toAbsolutePath().normalize();
            PrivateFiles.directory(directory);
            Path tokenFile = directory.resolve("setup-token");
            if (!Files.exists(tokenFile)) {
                try { PrivateFiles.create(tokenFile, (randomToken() + "\n").getBytes(StandardCharsets.UTF_8)); }
                catch (java.nio.file.FileAlreadyExistsException ignored) { }
            }
            setupToken = new String(PrivateFiles.read(tokenFile), StandardCharsets.UTF_8).trim();
            if (setupToken.length() < 24) throw new IllegalStateException("Invalid setup-token file.");
        }
    }

    public boolean setupRequired() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM vision_admin", Integer.class) == 0;
    }

    public Session setup(String username, String password, String suppliedToken, String clientKey) {
        checkRate(clientKey);
        if (suppliedToken == null || !MessageDigest.isEqual(setupToken.getBytes(StandardCharsets.UTF_8), suppliedToken.getBytes(StandardCharsets.UTF_8))) {
            failed(clientKey);
            throw new ApiException(HttpStatus.FORBIDDEN, "SETUP_TOKEN_REQUIRED", "Enter the setup token from this server's setup-token file.");
        }
        validateUsername(username);
        validateNewPassword(password);
        try {
            Session session = transactions.execute(status -> {
                if (!setupRequired()) throw new ApiException(HttpStatus.CONFLICT, "SETUP_COMPLETED", "The administrator account is already configured.");
                jdbc.update("INSERT INTO vision_admin(singleton_id,username,password_hash,created_at) VALUES(1,?,?,?)", username.trim(), PasswordHasher.hash(password), Instant.now().toString());
                return createSession(username.trim());
            });
            attempts.remove(clientKey);
            return session;
        } catch (DuplicateKeyException e) {
            throw new ApiException(HttpStatus.CONFLICT, "SETUP_COMPLETED", "The administrator account is already configured.");
        }
    }

    public Session login(String username, String password, String clientKey) {
        checkRate(clientKey);
        if (username == null || username.length() > 64 || password == null || password.length() > 256) {
            failed(clientKey);
            throw unauthorized();
        }
        List<String> hashes = jdbc.query("SELECT password_hash FROM vision_admin WHERE username=?", (rs, row) -> rs.getString(1), username.trim());
        boolean matches = PasswordHasher.matches(password, hashes.isEmpty() ? dummyPasswordHash : hashes.getFirst());
        if (!matches || hashes.isEmpty()) { failed(clientKey); throw unauthorized(); }
        attempts.remove(clientKey);
        return createSession(username.trim());
    }

    public Optional<String> authenticate(String token) {
        if (token == null || token.length() < 32 || token.length() > 128) return Optional.empty();
        List<String> usernames = jdbc.query("SELECT username FROM vision_session WHERE token_hash=? AND expires_at>?", (rs, row) -> rs.getString(1), digest(token), Instant.now().toEpochMilli());
        return usernames.stream().findFirst();
    }

    public void logout(String token) {
        if (token != null && token.length() <= 128) jdbc.update("DELETE FROM vision_session WHERE token_hash=?", digest(token));
    }

    private Session createSession(String username) {
        String raw = randomToken();
        Instant expiry = Instant.now().plus(sessionDuration);
        jdbc.update("INSERT INTO vision_session(token_hash,username,expires_at) VALUES(?,?,?)", digest(raw), username, expiry.toEpochMilli());
        return new Session(username, raw, expiry, sessionDuration);
    }
    private String randomToken() {
        byte[] bytes = new byte[32]; random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
    private static String digest(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
    private void checkRate(String key) {
        Attempt attempt = attempts.get(key);
        if (attempt != null && attempt.until > System.currentTimeMillis() && attempt.count >= 8)
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "LOGIN_RATE_LIMIT", "Too many sign-in attempts. Try again in 10 minutes.");
    }
    private void failed(String key) {
        if (attempts.size() >= 10_000) attempts.entrySet().removeIf(entry -> entry.getValue().until < System.currentTimeMillis());
        if (attempts.size() >= 10_000 && !attempts.containsKey(key)) throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "LOGIN_RATE_LIMIT", "Sign-in is temporarily rate limited. Try again shortly.");
        attempts.compute(key, (ignored, old) -> old == null || old.until < System.currentTimeMillis() ? new Attempt(1, System.currentTimeMillis() + 600_000) : new Attempt(old.count + 1, old.until));
    }
    @Scheduled(fixedDelay = 300_000)
    public void cleanup() {
        jdbc.update("DELETE FROM vision_session WHERE expires_at<?", Instant.now().toEpochMilli());
        attempts.entrySet().removeIf(entry -> entry.getValue().until < System.currentTimeMillis());
    }
    private static void validateUsername(String username) {
        if (username == null || !username.trim().matches("[\\p{L}\\p{N}_.@-]{3,64}")) throw ApiException.badRequest("Username must contain 3–64 letters, numbers, dots, underscores, @ or hyphens.");
    }
    private static void validateNewPassword(String password) {
        if (password == null || password.length() < 12 || password.length() > 256) throw ApiException.badRequest("Password must contain 12–256 characters.");
    }
    private static ApiException unauthorized() { return new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS", "Incorrect username or password."); }
    private record Attempt(int count, long until) { }
    public record Session(String username, String token, Instant expiresAt, Duration duration) { }
}
