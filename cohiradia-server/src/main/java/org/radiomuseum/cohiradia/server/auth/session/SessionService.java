package org.radiomuseum.cohiradia.server.auth.session;

import io.quarkus.qute.CheckedTemplate;
import io.quarkus.qute.TemplateInstance;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.core.NewCookie;
import jakarta.ws.rs.core.Response;
import org.radiomuseum.cohiradia.server.ApplicationConfiguration;
import org.radiomuseum.cohiradia.server.auth.shared.AuthPages;
import org.radiomuseum.cohiradia.server.auth.store.AuthRepository;
import org.radiomuseum.cohiradia.server.auth.store.User;
import org.radiomuseum.cohiradia.server.i18n.RequestLanguage;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * The common end of every sign-in method: once a method has established the user, it returns
 * {@link #signIn}. Everything behind the session cookie (roles, access rules, download links) is
 * independent of how the user signed in.
 */
@ApplicationScoped
public class SessionService {

    public static final String COOKIE = "cohiradia_session";

    static final String START_PAGE = "/view/recordings/";
    private static final String LOGIN_PAGE = "/view/login";
    private static final int MAX_TARGET = 1000;
    /** Printable ASCII without backslash, which browsers treat as a slash. */
    private static final Pattern URL_CHARACTERS = Pattern.compile("[\\x21-\\x7e&&[^\\\\]]*");
    private static final Pattern LOCAL_TARGET =
            Pattern.compile("/(files|view/(recordings|stats|admin))([/?][^\\\\\\s]*)?");

    @CheckedTemplate(basePath = "AuthPages")
    static class Templates {
        static native TemplateInstance downloadStarting(String link);
    }

    @Inject
    ApplicationConfiguration config;

    @Inject
    RequestLanguage language;

    @Inject
    AuthPages pages;

    @Inject
    AuthRepository repository;

    @Inject
    SignatureService signatures;

    /**
     * Starts the session and sends the browser to the page it came for. A remembered session
     * survives closing the browser, otherwise the cookie is dropped with it.
     */
    public Response signIn(User user, SignInMethod method, String next, boolean remember) {
        repository.signedIn(user.id(), language.current());
        return openTarget(allowedTargetOr(next, START_PAGE))
                .cookie(sessionCookie(user, method, remember)).build();
    }

    public Response signOut(String next) {
        return seeOther(allowedTargetOr(next, LOGIN_PAGE)).cookie(cookie("", 0)).build();
    }

    /** User id of a valid session cookie; whether that user is still active is up to the caller. */
    public Optional<Long> verify(String cookie) {
        return signatures.verifySession(cookie);
    }

    /** The login page, which leads to the given target afterwards; empty for none. */
    public static String loginPage(String target) {
        return LOGIN_PAGE + (target.isEmpty() ? "" : "?next=" + URLEncoder.encode(target, StandardCharsets.UTF_8));
    }

    /** The requested target if users may be sent there, otherwise the fallback. */
    public String allowedTargetOr(String target, String fallback) {
        return isAllowedTarget(target) ? target : fallback;
    }

    /** Where users may be sent after signing in or out: this application and the static site. */
    public boolean isAllowedTarget(String target) {
        return isLocalTarget(target) || target != null && target.length() <= MAX_TARGET
                && target.startsWith(config.siteOrigin() + "/") && URL_CHARACTERS.matcher(target).matches();
    }

    /** Pages of this application. */
    public static boolean isLocalTarget(String target) {
        return target != null && target.length() <= MAX_TARGET && LOCAL_TARGET.matcher(target).matches();
    }

    /** A download does not replace the page, so a plain redirect would leave the sign-in button on screen. */
    private Response.ResponseBuilder openTarget(String target) {
        return target.startsWith("/files/")
                ? Response.fromResponse(pages.page(200, Templates.downloadStarting(target)))
                : seeOther(target);
    }

    private NewCookie sessionCookie(User user, SignInMethod method, boolean remember) {
        var lifetime = lifetime(method, remember);
        return cookie(signatures.session(user.id(), method, lifetime),
                remember ? (int) lifetime.toSeconds() : NewCookie.DEFAULT_MAX_AGE);
    }

    private Duration lifetime(SignInMethod method, boolean remember) {
        return switch (method) {
            case MAGIC_LINK -> remember ? config.rememberedSessionLifetime() : config.sessionLifetime();
        };
    }

    /** Plain header: Response.seeOther() would make it absolute with the host the proxy uses. */
    private static Response.ResponseBuilder seeOther(String target) {
        return Response.status(Response.Status.SEE_OTHER).header("Location", target);
    }

    private NewCookie cookie(String value, int maxAge) {
        return new NewCookie.Builder(COOKIE).value(value).path("/").maxAge(maxAge)
                .httpOnly(true).secure(config.publicBaseUrl().startsWith("https:"))
                .sameSite(NewCookie.SameSite.LAX).build();
    }
}
