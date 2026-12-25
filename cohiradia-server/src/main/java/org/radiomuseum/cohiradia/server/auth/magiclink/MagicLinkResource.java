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
import org.radiomuseum.cohiradia.server.auth.store.AuthRepository;
import org.radiomuseum.cohiradia.server.i18n.RequestLanguage;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/** The login page with the magic-link form, and the page its mails link to. */
@Path("/view/login")
@Produces(MediaType.TEXT_HTML)
@Consumes(MediaType.APPLICATION_FORM_URLENCODED)
public class MagicLinkResource {

    /** Mail links open the confirm page: only its button redeems the token, so mail scanners cannot use it up. */
    @CheckedTemplate(basePath = "AuthPages")
    static class Templates {
        static native TemplateInstance login(String next, String email, boolean invalid);
        static native TemplateInstance loginSent(String email, String loginLink, long validMinutes);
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
        return pages.page(200, Templates.login(target(next), "", false));
    }

    @POST
    public Response request(@FormParam("email") String email, @FormParam("next") String next,
                            @Context HttpServerRequest request) {
        var address = email == null ? "" : email.trim();
        if (!AuthRepository.isValidEmail(address)) {
            return pages.page(400, Templates.login(target(next), address, true));
        }
        if (!limiter.allowClient(request)) {
            return pages.page(429, AuthPages.Templates.tooManyRequests());
        }
        magicLinks.request(address, next, language.current());
        return pages.page(200, Templates.loginSent(address, loginLink(target(next)), MagicLinkService.VALIDITY.toMinutes()));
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

    private static String loginLink(String target) {
        return "/view/login" + (target.isEmpty() ? "" : "?next=" + URLEncoder.encode(target, StandardCharsets.UTF_8));
    }

    private String target(String next) {
        return sessions.isAllowedTarget(next) ? next : "";
    }
}
