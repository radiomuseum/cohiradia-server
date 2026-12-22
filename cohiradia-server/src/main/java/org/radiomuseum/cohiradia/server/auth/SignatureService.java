package org.radiomuseum.cohiradia.server.auth;

import jakarta.annotation.PostConstruct;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import lombok.SneakyThrows;
import org.radiomuseum.cohiradia.server.ApplicationConfiguration;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Signs and verifies session cookies and download links with one HMAC-SHA256 key. The signed text
 * starts with its purpose, so a value issued for one use never validates for the other. Whether
 * the user is still active is checked by {@link AuthMechanism} on every request.
 */
@ApplicationScoped
public class SignatureService {

    /** Download paths that can be used with a signature instead of a session. */
    static final Pattern SIGNABLE = Pattern.compile("/files/(wav|dat|zip|wavzip|metalink)/\\d{1,9}");

    private static final SecureRandom RANDOM = new SecureRandom();

    @Inject
    ApplicationConfiguration config;

    @Inject
    AuthRepository repository;

    private SecretKeySpec key;

    @PostConstruct
    void init() {
        var secret = config.authSecret().filter(s -> !s.isBlank())
                .orElseGet(() -> repository.settingOrStore("signing-key", randomToken()));
        key = new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256");
    }

    /** 256 random bits, hex encoded. */
    public static String randomToken() {
        var bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    @SneakyThrows
    public static String sha256(String value) {
        return HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
    }

    /** Cookie value {@code <user id>.<expiry>.<sign-in method>.<signature>}. */
    public String session(long userId, SignInMethod method, Duration lifetime) {
        long expires = Instant.now().plus(lifetime).getEpochSecond();
        return "%d.%d.%s.%s".formatted(userId, expires, method.id(), sign(sessionText(userId, expires, method.id())));
    }

    public Optional<Long> verifySession(String cookie) {
        var fields = cookie.split("\\.", -1);
        return fields.length != 4 || SignInMethod.of(fields[2]).isEmpty() ? Optional.empty()
                : verify(sessionText(fields[0], fields[1], fields[2]), fields[0], fields[1], fields[3]);
    }

    private static String sessionText(Object user, Object expires, String method) {
        return "session|%s|%s|%s".formatted(user, expires, method);
    }

    /** Relative signed URL; part is null for downloads that have no part parameter. */
    public String downloadLink(String path, String part, long userId) {
        long expires = Instant.now().plus(config.downloadLinkLifetime()).getEpochSecond();
        return "%s?%su=%d&exp=%d&sig=%s".formatted(path, part == null ? "" : "part=" + part + "&",
                userId, expires, sign(downloadText(path, part, userId, expires)));
    }

    public Optional<Long> verifyDownload(String path, String part, String user, String expires, String signature) {
        if (!SIGNABLE.matcher(path).matches() || user == null || expires == null || signature == null) {
            return Optional.empty();
        }
        return verify(downloadText(path, part, user, expires), user, expires, signature);
    }

    private static String downloadText(String path, String part, Object user, Object expires) {
        return "download|%s|%s|%s|%s".formatted(path, part == null ? "" : part, user, expires);
    }

    private Optional<Long> verify(String text, String user, String expires, String signature) {
        if (!MessageDigest.isEqual(sign(text).getBytes(StandardCharsets.UTF_8),
                signature.getBytes(StandardCharsets.UTF_8))) {
            return Optional.empty();
        }
        return Long.parseLong(expires) <= Instant.now().getEpochSecond()
                ? Optional.empty() : Optional.of(Long.parseLong(user));
    }

    @SneakyThrows
    private String sign(String text) {
        var mac = Mac.getInstance("HmacSHA256");
        mac.init(key);
        return HexFormat.of().formatHex(mac.doFinal(text.getBytes(StandardCharsets.UTF_8)));
    }
}
