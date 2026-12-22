package org.radiomuseum.cohiradia.server.auth;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.radiomuseum.cohiradia.server.auth.AuthRepository.Purpose;

import java.time.Duration;
import java.util.Optional;

/** Sign-in method: whoever can read the mailbox of a user is that user. */
@ApplicationScoped
public class MagicLinkService {

    private static final Duration VALIDITY = Duration.ofMinutes(15);

    /** The proven user and the page they wanted, null for none. */
    public record Confirmed(User user, String next) {
    }

    @Inject
    AuthRepository repository;

    @Inject
    OneTimeTokens tokens;

    @Inject
    AuthMails mails;

    @Inject
    RateLimiter limiter;

    /** Mails a link if the address belongs to an active user; never tells the caller whether it does. */
    public void request(String email, String next) {
        repository.findUser(email).filter(User::active)
                .filter(user -> limiter.allowAddress("login", user.email()))
                .ifPresent(user -> mails.loginLink(user.email(), tokens.issue(Purpose.LOGIN, user.id(),
                        SessionService.isLocalTarget(next) ? next : null, VALIDITY)));
    }

    public Optional<Confirmed> confirm(String token) {
        return tokens.redeem(token, Purpose.LOGIN)
                .flatMap(t -> repository.findUser(t.subject()).filter(User::active)
                        .map(user -> new Confirmed(user, t.next())));
    }
}
