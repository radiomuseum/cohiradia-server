package org.radiomuseum.cohiradia.server.auth;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.core.NewCookie;
import jakarta.ws.rs.core.Response;
import org.radiomuseum.cohiradia.server.ApplicationConfiguration;
import org.radiomuseum.cohiradia.server.auth.AuthPages.Templates;
import org.radiomuseum.cohiradia.server.i18n.RequestLanguage;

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

    private static final String START_PAGE = "/view/recordings/";
    private static final String LOGIN_PAGE = "/view/login";
    private static final Pattern LOCAL_TARGET =
            Pattern.compile("/(files|view/(recordings|stats|admin))([/?][^\\\\\\s]*)?");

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
        repository.setLanguage(user.id(), language.current());
        var lifetime = lifetime(method, remember);
        var cookie = cookie(signatures.session(user.id(), method, lifetime),
                remember ? (int) lifetime.toSeconds() : NewCookie.DEFAULT_MAX_AGE);
        var target = isLocalTarget(next) ? next : START_PAGE;
        // A download does not replace the page, so a plain redirect would leave the sign-in button on screen.
        var response = target.startsWith("/files/")
                ? Response.fromResponse(pages.page(200, Templates.downloadStarting(target)))
                : seeOther(target);
        return response.cookie(cookie).build();
    }

    public Response signOut() {
        return seeOther(LOGIN_PAGE).cookie(cookie("", 0)).build();
    }

    /** User id of a valid session cookie; whether that user is still active is up to the caller. */
    public Optional<Long> verify(String cookie) {
        return signatures.verifySession(cookie);
    }

    /** Only pages of this application are valid targets after the sign-in. */
    public static boolean isLocalTarget(String target) {
        return target != null && target.length() <= 1000 && LOCAL_TARGET.matcher(target).matches();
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
