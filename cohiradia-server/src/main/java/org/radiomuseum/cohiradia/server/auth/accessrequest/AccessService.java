package org.radiomuseum.cohiradia.server.auth.accessrequest;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.radiomuseum.cohiradia.server.auth.shared.AuthMails;
import org.radiomuseum.cohiradia.server.auth.shared.OneTimeTokens;
import org.radiomuseum.cohiradia.server.auth.shared.RateLimiter;
import org.radiomuseum.cohiradia.server.auth.store.AccessRequest;
import org.radiomuseum.cohiradia.server.auth.store.AccessRequestRepository;
import org.radiomuseum.cohiradia.server.auth.store.AuthDatabase;
import org.radiomuseum.cohiradia.server.auth.store.EmailAddress;
import org.radiomuseum.cohiradia.server.auth.store.TokenRepository;
import org.radiomuseum.cohiradia.server.auth.store.TokenRepository.Purpose;
import org.radiomuseum.cohiradia.server.auth.store.User;
import org.radiomuseum.cohiradia.server.auth.store.UserRepository;
import org.radiomuseum.cohiradia.server.i18n.Language;

import java.time.Duration;
import java.util.Optional;

/** Who gets an account: access requests, the decisions on them and accounts created by admins. */
@ApplicationScoped
public class AccessService {

    static final Duration VERIFY_VALIDITY = Duration.ofHours(24);

    @Inject
    AuthDatabase database;

    @Inject
    UserRepository users;

    @Inject
    AccessRequestRepository requests;

    @Inject
    TokenRepository storedTokens;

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
        var address = EmailAddress.normalize(email);
        if (requests.hasPending(address) || !limiter.allowAddress("access", address)) {
            return;
        }
        if (users.findActive(address).isPresent()) {
            mails.alreadyApproved(address, language);
            return;
        }
        long id = requests.add(address, name, reason, language);
        var token = tokens.issue(Purpose.VERIFY_REQUEST, id, null, VERIFY_VALIDITY);
        mails.verifyRequest(address, language, token, VERIFY_VALIDITY);
    }

    /** Confirms the address of a request and notifies the admins. */
    public boolean confirm(String token) {
        var request = tokens.redeem(token, Purpose.VERIFY_REQUEST).flatMap(t -> requests.verify(t.subject()));
        request.ifPresent(r -> users.activeAdmins().forEach(admin -> mails.newRequest(admin, r)));
        return request.isPresent();
    }

    public Optional<AccessRequest> decide(long id, boolean approve, String by, String comment) {
        var decided = database.inTransaction(() -> storeDecision(id, approve, by, comment));
        decided.ifPresent(request -> {
            if (approve) {
                mails.approved(request.email(), request.language());
            } else {
                mails.rejected(request.email(), request.language(), comment);
            }
        });
        return decided;
    }

    /** An approved request and its user belong together, so both are stored or neither. */
    private Optional<AccessRequest> storeDecision(long id, boolean approve, String by, String comment) {
        var decided = requests.decide(id, approve, by, comment);
        if (approve) {
            decided.ifPresent(request -> users.save(request.email(), request.name(), false, request.language(), by));
        }
        return decided;
    }

    public User createUser(String email, String name, boolean admin, Language language, String by) {
        var user = users.save(email, name, admin, language, by);
        mails.approved(user.email(), language);
        return user;
    }

    /** Deletes the user with all access requests of the address and the unused links in mails. */
    public Optional<User> deleteUser(long id) {
        return database.inTransaction(() -> {
            var deleted = users.delete(id);
            deleted.ifPresent(this::deleteTraces);
            return deleted;
        });
    }

    private void deleteTraces(User user) {
        storedTokens.deleteAll(Purpose.LOGIN, user.id());
        requests.deleteAll(user.email()).forEach(id -> storedTokens.deleteAll(Purpose.VERIFY_REQUEST, id));
    }
}
