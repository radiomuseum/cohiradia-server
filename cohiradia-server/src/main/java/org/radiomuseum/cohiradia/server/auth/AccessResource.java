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

/** The public form to request access, and the page its confirmation mail links to. */
@Path("/view/access")
@Produces(MediaType.TEXT_HTML)
@Consumes(MediaType.APPLICATION_FORM_URLENCODED)
public class AccessResource {

    static final int MAX_NAME = 100;
    static final int MAX_REASON = 2000;

    @Inject
    AccessService access;

    @Inject
    RateLimiter limiter;

    @GET
    public Response form() {
        return AuthPages.access(200, "", "", "", "");
    }

    @POST
    public Response request(@FormParam("name") String name, @FormParam("email") String email,
                            @FormParam("reason") String reason, @Context HttpServerRequest request) {
        if (!limiter.allowClient(request)) {
            return AuthPages.tooManyRequests();
        }
        // One line only: the name appears in the mail to the admins.
        var cleanName = name == null ? "" : name.replaceAll("\\s+", " ").trim();
        var cleanReason = reason == null ? "" : reason.trim();
        var error = cleanName.isEmpty() || cleanName.length() > MAX_NAME ? "Please enter your name."
                : !AccessService.isValidEmail(email) ? "Please enter a valid e-mail address."
                : cleanReason.isEmpty() || cleanReason.length() > MAX_REASON
                ? "Please tell us why you need access (at most " + MAX_REASON + " characters)." : null;
        if (error != null) {
            return AuthPages.access(400, error, cleanName, email == null ? "" : email, cleanReason);
        }
        access.request(email, cleanName, cleanReason);
        return AuthPages.message(200, "Check your mailbox",
                "We have sent you a mail. Please open the link in it to continue.", "/view/login", "Back to sign-in");
    }

    @GET
    @Path("/confirm")
    public Response confirmation(@QueryParam("token") String token) {
        return AuthPages.confirm("Confirm your request", "/view/access/confirm", token, "Submit request", null);
    }

    @POST
    @Path("/confirm")
    public Response confirm(@FormParam("token") String token) {
        return access.confirm(token)
                ? AuthPages.message(200, "Request submitted",
                        "An administrator will review your request. You will receive a mail with the decision.",
                        "https://www.cohiradia.org", "Back to cohiradia.org")
                : AuthPages.message(400, "Link not valid",
                        "This link has expired or was already used.", "/view/access", "Request access");
    }
}
