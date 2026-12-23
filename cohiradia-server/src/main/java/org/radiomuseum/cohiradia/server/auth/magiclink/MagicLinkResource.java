package org.radiomuseum.cohiradia.server.auth.magiclink;

import io.quarkus.qute.CheckedTemplate;
import io.quarkus.qute.TemplateInstance;
import io.vertx.core.http.HttpServerRequest;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.FormParam;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.radiomuseum.cohiradia.server.ApplicationConfiguration;
import org.radiomuseum.cohiradia.server.auth.session.SessionService;
import org.radiomuseum.cohiradia.server.auth.session.SignInMethod;
import org.radiomuseum.cohiradia.server.auth.shared.AuthPages;
import org.radiomuseum.cohiradia.server.auth.shared.RateLimiter;
import org.radiomuseum.cohiradia.server.i18n.RequestLanguage;

/** The login page with the magic-link form, and the page its mails link to. */
@Path("/view/login")
@Produces(MediaType.TEXT_HTML)
@Consumes(MediaType.APPLICATION_FORM_URLENCODED)
public class MagicLinkResource {

    /** Mail links open the confirm page: only its button redeems the token, so mail scanners cannot use it up. */
    @CheckedTemplate(basePath = "AuthPages")
    static class Templates {
        static native TemplateInstance login(String next);
        static native TemplateInstance loginSent(long validMinutes);
        static native TemplateInstance loginConfirm(String token, long rememberDays);
        static native TemplateInstance loginInvalid();
    }

    @Inject
    MagicLinkService magicLinks;

    @Inject
    SessionService sessions;

    @Inject
    RequestLanguage language;

    @Inject
    AuthPages pages;

    @Inject
    RateLimiter limiter;

    @Inject
    ApplicationConfiguration config;

    @GET
    public Response form(@QueryParam("next") String next) {
        return pages.page(200, Templates.login(sessions.isAllowedTarget(next) ? next : ""));
    }

    @POST
    public Response request(@FormParam("email") String email, @FormParam("next") String next,
                            @Context HttpServerRequest request) {
        if (!limiter.allowClient(request)) {
            return pages.page(429, AuthPages.Templates.tooManyRequests());
        }
        magicLinks.request(email, next, language.current());
        return pages.page(200, Templates.loginSent(MagicLinkService.VALIDITY.toMinutes()));
    }

    @GET
    @Path("/confirm")
    public Response confirmation(@QueryParam("token") String token) {
        return pages.page(200, Templates.loginConfirm(token == null ? "" : token,
                config.rememberedSessionLifetime().toDays()));
    }

    @POST
    @Path("/confirm")
    public Response confirm(@FormParam("token") String token, @FormParam("remember") boolean remember) {
        return magicLinks.confirm(token)
                .map(confirmed -> sessions.signIn(confirmed.user(), SignInMethod.MAGIC_LINK, confirmed.next(), remember))
                .orElseGet(() -> pages.page(400, Templates.loginInvalid()));
    }
}
