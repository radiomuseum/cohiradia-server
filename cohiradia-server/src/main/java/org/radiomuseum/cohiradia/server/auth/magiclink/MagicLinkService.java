package org.radiomuseum.cohiradia.server.auth.magiclink;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.radiomuseum.cohiradia.server.auth.session.SessionService;
import org.radiomuseum.cohiradia.server.auth.shared.AuthMails;
import org.radiomuseum.cohiradia.server.auth.shared.OneTimeTokens;
import org.radiomuseum.cohiradia.server.auth.shared.RateLimiter;
import org.radiomuseum.cohiradia.server.auth.store.AuthRepository;
import org.radiomuseum.cohiradia.server.auth.store.AuthRepository.Purpose;
import org.radiomuseum.cohiradia.server.auth.store.User;
import org.radiomuseum.cohiradia.server.i18n.Language;

import java.time.Duration;
import java.util.Optional;

/** Sign-in method: whoever can read the mailbox of a user is that user. */
@ApplicationScoped
public class MagicLinkService {

    static final Duration VALIDITY = Duration.ofMinutes(15);

    /** The proven user and the page they wanted, null for none. */
    public record Confirmed(User user, String next) {
    }

    @Inject
    AuthRepository repository;

    @Inject
    SessionService sessions;

    @Inject
    OneTimeTokens tokens;

    @Inject
    AuthMails mails;

    @Inject
    RateLimiter limiter;

    /** Mails a link if the address belongs to an active user; never tells the caller whether it does. */
    public void request(String email, String next, Language language) {
        repository.findUser(email).filter(User::active)
                .filter(user -> limiter.allowAddress("login", user.email()))
                .ifPresent(user -> mailLink(user, sessions.isAllowedTarget(next) ? next : null, language));
    }

    private void mailLink(User user, String next, Language language) {
        var token = tokens.issue(Purpose.LOGIN, user.id(), next, VALIDITY);
        mails.loginLink(user.email(), language, token, VALIDITY);
    }

    public Optional<Confirmed> confirm(String token) {
        return tokens.redeem(token, Purpose.LOGIN)
                .flatMap(t -> repository.findUser(t.subject()).filter(User::active)
                        .map(user -> new Confirmed(user, t.next())));
    }
}
