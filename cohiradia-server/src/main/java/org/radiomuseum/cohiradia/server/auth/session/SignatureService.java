package org.radiomuseum.cohiradia.server.auth.session;

import jakarta.annotation.PostConstruct;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import lombok.SneakyThrows;
import org.radiomuseum.cohiradia.server.ApplicationConfiguration;
import org.radiomuseum.cohiradia.server.auth.shared.OneTimeTokens;
import org.radiomuseum.cohiradia.server.auth.store.AuthRepository;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Signs and verifies session cookies and download links with one HMAC-SHA256 key. The signed text
 * starts with its purpose, so a value issued for one use never validates for the other. Whether
 * the user is still active is checked by {@code AuthMechanism} on every request.
 */
@ApplicationScoped
public class SignatureService {

    /** Download paths that can be used with a signature instead of a session. */
    static final Pattern SIGNABLE = Pattern.compile("/files/(wav|dat|zip|wavzip|metalink)/\\d{1,9}");

    @Inject
    ApplicationConfiguration config;

    @Inject
    AuthRepository repository;

    private SecretKeySpec key;

    @PostConstruct
    void init() {
        var secret = config.authSecret().filter(s -> !s.isBlank())
                .orElseGet(() -> repository.settingOrStore("signing-key", OneTimeTokens.randomToken()));
        key = new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256");
    }

    /** Cookie value {@code <user id>.<expiry>.<sign-in method>.<signature>}. */
    public String session(long userId, SignInMethod method, Duration lifetime) {
        long expires = Instant.now().plus(lifetime).getEpochSecond();
        var signature = sign(sessionText(userId, expires, method.id()));
        return "%d.%d.%s.%s".formatted(userId, expires, method.id(), signature);
    }

    public Optional<Long> verifySession(String cookie) {
        var fields = cookie.split("\\.", -1);
        if (fields.length != 4 || SignInMethod.of(fields[2]).isEmpty()) {
            return Optional.empty();
        }
        var user = fields[0];
        var expires = fields[1];
        var method = fields[2];
        var signature = fields[3];
        return verify(sessionText(user, expires, method), user, expires, signature);
    }

    private static String sessionText(Object user, Object expires, String method) {
        return "session|%s|%s|%s".formatted(user, expires, method);
    }

    /** Relative signed URL; part is null for downloads that have no part parameter. */
    public String downloadLink(String path, String part, long userId) {
        long expires = Instant.now().plus(config.downloadLinkLifetime()).getEpochSecond();
        var partParameter = part == null ? "" : "part=" + part + "&";
        var signature = sign(downloadText(path, part, userId, expires));
        return "%s?%su=%d&exp=%d&sig=%s".formatted(path, partParameter, userId, expires, signature);
    }

    public Optional<Long> verifyDownload(String path, String part, String user, String expires, String signature) {
        boolean complete = user != null && expires != null && signature != null;
        if (!complete || !SIGNABLE.matcher(path).matches()) {
            return Optional.empty();
        }
        return verify(downloadText(path, part, user, expires), user, expires, signature);
    }

    private static String downloadText(String path, String part, Object user, Object expires) {
        return "download|%s|%s|%s|%s".formatted(path, part == null ? "" : part, user, expires);
    }

    private Optional<Long> verify(String text, String user, String expires, String signature) {
        // The signature comes first: only then are user and expiry known to be numbers.
        return isSignatureOf(text, signature) && !isExpired(expires)
                ? Optional.of(Long.parseLong(user)) : Optional.empty();
    }

    /** Compares in constant time, so that response times reveal nothing about the signature. */
    private boolean isSignatureOf(String text, String signature) {
        return MessageDigest.isEqual(sign(text).getBytes(StandardCharsets.UTF_8),
                signature.getBytes(StandardCharsets.UTF_8));
    }

    private static boolean isExpired(String expires) {
        return Long.parseLong(expires) <= Instant.now().getEpochSecond();
    }

    @SneakyThrows
    private String sign(String text) {
        var mac = Mac.getInstance("HmacSHA256");
        mac.init(key);
        return HexFormat.of().formatHex(mac.doFinal(text.getBytes(StandardCharsets.UTF_8)));
    }
}
