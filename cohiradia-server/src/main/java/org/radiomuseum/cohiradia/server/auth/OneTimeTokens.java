package org.radiomuseum.cohiradia.server.auth;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.radiomuseum.cohiradia.server.auth.AuthRepository.Purpose;
import org.radiomuseum.cohiradia.server.auth.AuthRepository.Token;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

/** Random tokens for links in mails, valid once and for a limited time. Only hashes are stored. */
@ApplicationScoped
public class OneTimeTokens {

    @Inject
    AuthRepository repository;

    public String issue(Purpose purpose, long subject, String next, Duration validity) {
        var token = SignatureService.randomToken();
        repository.addToken(SignatureService.sha256(token), purpose, subject, next, Instant.now().plus(validity));
        return token;
    }

    public Optional<Token> redeem(String token, Purpose purpose) {
        return token == null ? Optional.empty() : repository.takeToken(SignatureService.sha256(token), purpose);
    }
}
