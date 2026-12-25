package org.radiomuseum.cohiradia.server.auth.security;

import io.quarkus.security.identity.IdentityProviderManager;
import io.quarkus.security.identity.SecurityIdentity;
import io.quarkus.security.runtime.QuarkusPrincipal;
import io.quarkus.security.runtime.QuarkusSecurityIdentity;
import io.quarkus.vertx.http.runtime.security.ChallengeData;
import io.quarkus.vertx.http.runtime.security.HttpAuthenticationMechanism;
import io.smallrye.mutiny.Uni;
import io.vertx.core.http.HttpMethod;
import io.vertx.ext.web.RoutingContext;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.radiomuseum.cohiradia.server.ApplicationConfiguration;
import org.radiomuseum.cohiradia.server.auth.session.SessionService;
import org.radiomuseum.cohiradia.server.auth.session.SignatureService;
import org.radiomuseum.cohiradia.server.auth.store.AuthRepository;
import org.radiomuseum.cohiradia.server.auth.store.User;
import org.radiomuseum.cohiradia.server.i18n.Language;
import org.radiomuseum.cohiradia.server.i18n.RequestLanguage;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Optional;
import java.util.Set;

/**
 * Establishes who is calling, for JAX-RS resources and static files alike:
 * <ol>
 *   <li>{@code X-Admin-Token} (scripts), only below {@code /api/admin}, fail-closed without config</li>
 *   <li>a signed download link, only for the exact download it was issued for</li>
 *   <li>the signed session cookie</li>
 * </ol>
 * Links and cookies only count while their user is active. What the caller may do is decided by
 * {@link AccessPolicy}.
 */
@ApplicationScoped
public class AuthMechanism implements HttpAuthenticationMechanism {

    public static final String ADMIN_HEADER = "X-Admin-Token";
    public static final String USER_ID = "user-id";

    public static final String ROLE_USER = "user";
    public static final String ROLE_ADMIN = "admin";
    /** Caller holds a valid link for the requested download, and nothing else. */
    public static final String ROLE_SIGNED_LINK = "signed-link";

    @Inject
    ApplicationConfiguration config;

    @Inject
    SignatureService signatures;

    @Inject
    SessionService sessions;

    @Inject
    AuthRepository repository;

    @Override
    public Uni<SecurityIdentity> authenticate(RoutingContext context, IdentityProviderManager manager) {
        return Uni.createFrom().item(identify(context).orElse(null));
    }

    private Optional<SecurityIdentity> identify(RoutingContext context) {
        return byAdminToken(context)
                .or(() -> bySignedLink(context))
                .or(() -> bySessionCookie(context));
    }

    private Optional<SecurityIdentity> byAdminToken(RoutingContext context) {
        if (!context.normalizedPath().startsWith("/api/admin/") || !hasAdminToken(context)) {
            return Optional.empty();
        }
        return Optional.of(QuarkusSecurityIdentity.builder()
                .setPrincipal(new QuarkusPrincipal("admin-token")).addRole(ROLE_ADMIN).build());
    }

    private Optional<SecurityIdentity> bySignedLink(RoutingContext context) {
        var query = context.queryParams();
        if (!query.contains("sig") || query.getAll("part").size() > 1) {
            return Optional.empty();
        }
        return signatures.verifyDownload(context.normalizedPath(),
                        query.get("part"), query.get("u"), query.get("exp"), query.get("sig"))
                .flatMap(this::activeUser)
                .map(user -> identity(user, ROLE_SIGNED_LINK));
    }

    private Optional<SecurityIdentity> bySessionCookie(RoutingContext context) {
        return Optional.ofNullable(context.request().getCookie(SessionService.COOKIE))
                .flatMap(cookie -> sessions.verify(cookie.getValue()))
                .flatMap(this::activeUser)
                .map(user -> identity(user, sessionRoles(user)));
    }

    private static String[] sessionRoles(User user) {
        return user.admin() ? new String[]{ROLE_USER, ROLE_ADMIN} : new String[]{ROLE_USER};
    }

    private Optional<User> activeUser(long id) {
        return repository.findUser(id).filter(User::active);
    }

    private static SecurityIdentity identity(User user, String... roles) {
        return QuarkusSecurityIdentity.builder()
                .setPrincipal(new QuarkusPrincipal(user.email()))
                .addRoles(Set.of(roles))
                .addAttribute(USER_ID, user.id())
                .build();
    }

    private boolean hasAdminToken(RoutingContext context) {
        var expected = config.adminToken().orElse("");
        var provided = context.request().getHeader(ADMIN_HEADER);
        return !expected.isBlank() && provided != null && MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8), provided.getBytes(StandardCharsets.UTF_8));
    }

    /** The language of the requested page applies to the login, too, but must not override a switch made there. */
    private static String loginPage(RoutingContext context) {
        var target = RequestLanguage.withoutLanguage(context.request().uri());
        return "/view/login?next=" + URLEncoder.encode(target, StandardCharsets.UTF_8)
                + Language.of(context.queryParams().get("lang")).map(language -> "&lang=" + language.code()).orElse("");
    }

    /** Browsers opening a page or a download go to the login form, everything else gets a 401. */
    @Override
    public Uni<ChallengeData> getChallenge(RoutingContext context) {
        return Uni.createFrom().item(isBrowserNavigation(context)
                ? new ChallengeData(303, "Location", loginPage(context))
                : new ChallengeData(401, null, null));
    }

    private static boolean isBrowserNavigation(RoutingContext context) {
        var request = context.request();
        var accept = request.getHeader("Accept");
        return request.method() == HttpMethod.GET
                && accept != null && accept.contains("text/html")
                && SessionService.isLocalTarget(request.uri());
    }
}
