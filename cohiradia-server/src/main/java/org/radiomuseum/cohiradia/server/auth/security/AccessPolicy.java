package org.radiomuseum.cohiradia.server.auth.security;

import io.quarkus.runtime.LaunchMode;
import io.quarkus.security.identity.SecurityIdentity;
import io.quarkus.vertx.http.runtime.security.HttpSecurityPolicy;
import io.smallrye.mutiny.Uni;
import io.vertx.core.http.HttpMethod;
import io.vertx.ext.web.RoutingContext;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.radiomuseum.cohiradia.server.ApplicationConfiguration;

import java.util.Set;
import java.util.regex.Pattern;

/**
 * The single place that decides which path needs which role. Global policy (no name), so it covers
 * every request including static files. Unknown paths require the admin role: a new endpoint
 * stays closed until it is listed here.
 */
@ApplicationScoped
public class AccessPolicy implements HttpSecurityPolicy {

    /**
     * Read-only metadata and the sign-in state, used by the static site cohiradia.org without login. Matched strictly:
     * encoded separators must not turn a public prefix into a way to other paths.
     */
    private static final Pattern PUBLIC_READ =
            Pattern.compile("/api/metadata(/[A-Za-z0-9-]+)*/?|/api/userinfo|/api/health|/view/css/app\\.css");

    private static final String LOGOUT = "/view/logout";

    private static final Set<String> PUBLIC_FORMS = Set.of(
            "/view/login", "/view/login/confirm", LOGOUT, "/view/access", "/view/access/confirm");

    private static final Pattern USER = Pattern.compile("/(files|view/recordings)(/.*)?");

    @Inject
    ApplicationConfiguration config;

    @Override
    public Uni<CheckResult> checkPermission(RoutingContext context, Uni<SecurityIdentity> identity,
                                            AuthorizationRequestContext requestContext) {
        var path = context.normalizedPath();
        var method = context.request().method();
        boolean read = method == HttpMethod.GET || method == HttpMethod.HEAD;

        if ((read || method == HttpMethod.OPTIONS) && PUBLIC_READ.matcher(path).matches()) {
            return CheckResult.permit();
        }
        if (LaunchMode.current() == LaunchMode.DEVELOPMENT && path.startsWith("/q/")) {
            return CheckResult.permit();
        }
        if (PUBLIC_FORMS.contains(path)) {
            return read || sameOrigin(context) || path.equals(LOGOUT) && maySignOut(context)
                    ? CheckResult.permit() : CheckResult.deny();
        }
        return identity.map(caller -> {
            boolean allowed = caller.hasRole(AuthMechanism.ROLE_ADMIN)
                    || read && USER.matcher(path).matches()
                    && (caller.hasRole(AuthMechanism.ROLE_USER) || caller.hasRole(AuthMechanism.ROLE_SIGNED_LINK));
            // The admin token is a custom header and cannot be sent by a foreign page, a cookie can.
            boolean cookie = caller.getAttribute(AuthMechanism.USER_ID) != null;
            return allowed && (read || !cookie || sameOrigin(context)) ? CheckResult.PERMIT : CheckResult.DENY;
        });
    }

    /**
     * The static site may sign users out, nothing else. Privacy settings can hide the origin; signing out
     * is harmless enough to accept that, unless the browser says that the request comes from another site.
     */
    private boolean maySignOut(RoutingContext context) {
        var origin = context.request().getHeader("Origin");
        if (origin == null || origin.equals("null")) {
            return !"cross-site".equalsIgnoreCase(context.request().getHeader("Sec-Fetch-Site"));
        }
        return config.siteOrigin().equalsIgnoreCase(origin);
    }

    /** CSRF protection for state-changing requests; browsers always send Origin with them. */
    private boolean sameOrigin(RoutingContext context) {
        var origin = context.request().getHeader("Origin");
        return origin != null && origin.equalsIgnoreCase(config.publicBaseUrl().replaceAll("/+$", ""));
    }
}
