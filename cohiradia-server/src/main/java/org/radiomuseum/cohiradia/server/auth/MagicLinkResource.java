package org.radiomuseum.cohiradia.server.auth;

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

/** The login page with the magic-link form, and the page its mails link to. */
@Path("/view/login")
@Produces(MediaType.TEXT_HTML)
@Consumes(MediaType.APPLICATION_FORM_URLENCODED)
public class MagicLinkResource {

    @Inject
    MagicLinkService magicLinks;

    @Inject
    SessionService sessions;

    @Inject
    RateLimiter limiter;

    @Inject
    ApplicationConfiguration config;

    @GET
    public Response form(@QueryParam("next") String next) {
        return AuthPages.login(next);
    }

    @POST
    public Response request(@FormParam("email") String email, @FormParam("next") String next,
                            @Context HttpServerRequest request) {
        if (!limiter.allowClient(request)) {
            return AuthPages.tooManyRequests();
        }
        magicLinks.request(email, next);
        return AuthPages.message(200, "Check your mailbox",
                "If this address has access, we have sent a sign-in link to it. The link is valid for 15 minutes.",
                "/view/access", "No access yet? Request access");
    }

    @GET
    @Path("/confirm")
    public Response confirmation(@QueryParam("token") String token) {
        return AuthPages.confirm("Sign in", "/view/login/confirm", token, "Sign in",
                config.rememberedSessionLifetime().toDays());
    }

    @POST
    @Path("/confirm")
    public Response confirm(@FormParam("token") String token, @FormParam("remember") boolean remember) {
        return magicLinks.confirm(token)
                .map(confirmed -> sessions.signIn(confirmed.user(), SignInMethod.MAGIC_LINK, confirmed.next(), remember))
                .orElseGet(() -> AuthPages.message(400, "Link not valid",
                        "This sign-in link has expired or was already used.", "/view/login", "Request a new link"));
    }
}
