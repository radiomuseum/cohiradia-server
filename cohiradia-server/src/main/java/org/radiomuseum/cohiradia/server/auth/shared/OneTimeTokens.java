package org.radiomuseum.cohiradia.server.auth.shared;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import lombok.SneakyThrows;
import org.radiomuseum.cohiradia.server.auth.store.AuthRepository;
import org.radiomuseum.cohiradia.server.auth.store.AuthRepository.Purpose;
import org.radiomuseum.cohiradia.server.auth.store.AuthRepository.Token;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Optional;

/** Random tokens for links in mails, valid once and for a limited time. Only hashes are stored. */
@ApplicationScoped
public class OneTimeTokens {

    private static final SecureRandom RANDOM = new SecureRandom();

    @Inject
    AuthRepository repository;

    public String issue(Purpose purpose, long subject, String next, Duration validity) {
        var token = randomToken();
        repository.addToken(sha256(token), purpose, subject, next, Instant.now().plus(validity));
        return token;
    }

    public Optional<Token> redeem(String token, Purpose purpose) {
        return token == null ? Optional.empty() : repository.takeToken(sha256(token), purpose);
    }

    /** 256 random bits, hex encoded. */
    public static String randomToken() {
        var bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    @SneakyThrows
    private static String sha256(String value) {
        return HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
    }
}
