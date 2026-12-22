package org.radiomuseum.cohiradia.server.auth;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.radiomuseum.cohiradia.server.auth.AuthRepository.Purpose;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Magic-link login and the access-request workflow. The public operations never tell the caller
 * whether an address is known; whatever there is to say goes to the mailbox.
 */
@ApplicationScoped
public class LoginService {

    public static final String START_PAGE = "/view2/recordings/";

    private static final Duration LOGIN_VALIDITY = Duration.ofMinutes(15);
    private static final Duration VERIFY_VALIDITY = Duration.ofHours(24);
    private static final int MAX_PER_ADDRESS = 5;
    private static final int MAX_PER_CLIENT = 30;

    private static final Pattern EMAIL = Pattern.compile("[^\\s@<>\",;:\\\\]+@[^\\s@<>\",;:\\\\]+\\.[^\\s@<>\",;:\\\\]+");
    private static final Pattern LOCAL_TARGET = Pattern.compile("/(files|view|view2/(recordings|stats|admin))([/?][^\\\\\\s]*)?");

    public record Login(User user, String next) {
    }

    @Inject
    AuthRepository repository;

    @Inject
    AuthMails mails;

    @Inject
    RateLimiter limiter;

    public static boolean isValidEmail(String email) {
        var normalized = AuthRepository.normalize(email);
        return normalized.length() <= 254 && EMAIL.matcher(normalized).matches();
    }

    /** Only pages of this application are valid redirect targets after the login. */
    public static boolean isLocalTarget(String target) {
        return target != null && target.length() <= 1000 && LOCAL_TARGET.matcher(target).matches();
    }

    /** False when this client sent too many requests. */
    public boolean allowClient(String address) {
        return limiter.tryAcquire("client|" + address, MAX_PER_CLIENT);
    }

    /** Mails a login link if the address belongs to an active user. */
    public void requestLogin(String email, String next) {
        repository.findUser(email).filter(User::active)
                .filter(user -> limiter.tryAcquire("login|" + user.email(), MAX_PER_ADDRESS))
                .ifPresent(user -> mails.loginLink(user.email(),
                        issue(Purpose.LOGIN, user.id(), isLocalTarget(next) ? next : null, LOGIN_VALIDITY)));
    }

    public Optional<Login> confirmLogin(String token) {
        return take(token, Purpose.LOGIN)
                .flatMap(t -> repository.findUser(t.subject()).filter(User::active)
                        .map(user -> new Login(user, t.next() == null ? START_PAGE : t.next())));
    }

    /** Stores the request and mails a confirmation link; active users get a login link instead. */
    public void requestAccess(String email, String name, String reason) {
        if (repository.findUser(email).filter(User::active).isPresent()) {
            requestLogin(email, null);
            return;
        }
        if (repository.hasPendingRequest(email)
                || !limiter.tryAcquire("access|" + AuthRepository.normalize(email), MAX_PER_ADDRESS)) {
            return;
        }
        long id = repository.addRequest(email, name, reason);
        mails.verifyRequest(AuthRepository.normalize(email), issue(Purpose.VERIFY_REQUEST, id, null, VERIFY_VALIDITY));
    }

    /** Confirms the address of a request and notifies the admins. */
    public boolean confirmAccess(String token) {
        var request = take(token, Purpose.VERIFY_REQUEST).flatMap(t -> repository.verifyRequest(t.subject()));
        request.ifPresent(r -> repository.activeAdmins().forEach(admin -> mails.newRequest(admin.email(), r)));
        return request.isPresent();
    }

    public Optional<AccessRequest> decide(long id, boolean approve, String by, String comment) {
        var decided = repository.decide(id, approve, by, comment);
        decided.ifPresent(request -> {
            if (approve) {
                mails.approved(request.email());
            } else {
                mails.rejected(request.email(), comment);
            }
        });
        return decided;
    }

    public User createUser(String email, String name, boolean admin, String by) {
        var user = repository.saveUser(email, name, admin, by);
        mails.approved(user.email());
        return user;
    }

    private String issue(Purpose purpose, long subject, String next, Duration validity) {
        var token = SignatureService.randomToken();
        repository.addToken(SignatureService.sha256(token), purpose, subject, next, Instant.now().plus(validity));
        return token;
    }

    private Optional<AuthRepository.Token> take(String token, Purpose purpose) {
        return token == null ? Optional.empty() : repository.takeToken(SignatureService.sha256(token), purpose);
    }
}
