package org.radiomuseum.cohiradia.server.auth.accessrequest;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.radiomuseum.cohiradia.server.auth.shared.AuthMails;
import org.radiomuseum.cohiradia.server.auth.shared.OneTimeTokens;
import org.radiomuseum.cohiradia.server.auth.shared.RateLimiter;
import org.radiomuseum.cohiradia.server.auth.store.AccessRequest;
import org.radiomuseum.cohiradia.server.auth.store.AuthRepository;
import org.radiomuseum.cohiradia.server.auth.store.AuthRepository.Purpose;
import org.radiomuseum.cohiradia.server.auth.store.User;
import org.radiomuseum.cohiradia.server.i18n.Language;

import java.time.Duration;
import java.util.Optional;

/** Who gets an account: access requests, the decisions on them and accounts created by admins. */
@ApplicationScoped
public class AccessService {

    static final Duration VERIFY_VALIDITY = Duration.ofHours(24);

    @Inject
    AuthRepository repository;

    @Inject
    OneTimeTokens tokens;

    @Inject
    AuthMails mails;

    @Inject
    RateLimiter limiter;

    /**
     * Stores the request and mails a confirmation link. Active users are told by mail that they
     * already have access; the caller never learns whether an address is known.
     */
    public void request(String email, String name, String reason, Language language) {
        var address = AuthRepository.normalize(email);
        if (repository.hasPendingRequest(address) || !limiter.allowAddress("access", address)) {
            return;
        }
        if (repository.findUser(address).filter(User::active).isPresent()) {
            mails.alreadyApproved(address, language);
            return;
        }
        long id = repository.addRequest(address, name, reason, language);
        var token = tokens.issue(Purpose.VERIFY_REQUEST, id, null, VERIFY_VALIDITY);
        mails.verifyRequest(address, language, token, VERIFY_VALIDITY);
    }

    /** Confirms the address of a request and notifies the admins. */
    public boolean confirm(String token) {
        var request = tokens.redeem(token, Purpose.VERIFY_REQUEST).flatMap(t -> repository.verifyRequest(t.subject()));
        request.ifPresent(r -> repository.activeAdmins().forEach(admin -> mails.newRequest(admin, r)));
        return request.isPresent();
    }

    public Optional<AccessRequest> decide(long id, boolean approve, String by, String comment) {
        var decided = repository.decide(id, approve, by, comment);
        decided.ifPresent(request -> {
            if (approve) {
                mails.approved(request.email(), request.language());
            } else {
                mails.rejected(request.email(), request.language(), comment);
            }
        });
        return decided;
    }

    public User createUser(String email, String name, boolean admin, Language language, String by) {
        var user = repository.saveUser(email, name, admin, language, by);
        mails.approved(user.email(), language);
        return user;
    }
}
