package org.radiomuseum.cohiradia.server.view2;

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
import jakarta.ws.rs.core.NewCookie;
import jakarta.ws.rs.core.Response;
import org.radiomuseum.cohiradia.server.ApplicationConfiguration;
import org.radiomuseum.cohiradia.server.auth.AuthMechanism;
import org.radiomuseum.cohiradia.server.auth.LoginService;
import org.radiomuseum.cohiradia.server.auth.SignatureService;

/**
 * Public pages: magic-link login, logout and the access request form. Links from mails only show a
 * confirmation button; the token is redeemed by the POST, so mail scanners cannot use it up.
 */
@Path("/view2")
@Produces(MediaType.TEXT_HTML)
@Consumes(MediaType.APPLICATION_FORM_URLENCODED)
public class AuthViewResource {

    static final int MAX_NAME = 100;
    static final int MAX_REASON = 2000;

    @Inject
    LoginService logins;

    @Inject
    SignatureService signatures;

    @Inject
    ApplicationConfiguration config;

    @CheckedTemplate
    public static class Templates {
        public static native TemplateInstance login(String next);
        public static native TemplateInstance access(String error, String name, String email, String reason);
        public static native TemplateInstance confirm(String title, String action, String token, String button);
        public static native TemplateInstance message(String title, String text, String link, String linkText, boolean forward);
    }

    @GET
    @Path("/login")
    public Response loginForm(@QueryParam("next") String next) {
        return page(200, Templates.login(LoginService.isLocalTarget(next) ? next : ""));
    }

    @POST
    @Path("/login")
    public Response login(@FormParam("email") String email, @FormParam("next") String next,
                          @Context HttpServerRequest request) {
        if (!allowed(request)) {
            return tooManyRequests();
        }
        logins.requestLogin(email, next);
        return page(200, Templates.message("Check your mailbox",
                "If this address has access, we have sent a sign-in link to it. The link is valid for 15 minutes.",
                "/view2/access", "No access yet? Request access", false));
    }

    @GET
    @Path("/login/confirm")
    public Response loginConfirmation(@QueryParam("token") String token) {
        return page(200, Templates.confirm("Sign in", "/view2/login/confirm", token == null ? "" : token, "Sign in"));
    }

    @POST
    @Path("/login/confirm")
    public Response confirmLogin(@FormParam("token") String token) {
        var login = logins.confirmLogin(token);
        if (login.isEmpty()) {
            return page(400, Templates.message("Link not valid",
                    "This sign-in link has expired or was already used.", "/view2/login", "Request a new link", false));
        }
        var cookie = cookie(signatures.session(login.get().user().id()), (int) config.sessionLifetime().toSeconds());
        var next = login.get().next();
        // A download does not replace the page, so a plain redirect would leave the sign-in button on screen.
        return next.startsWith("/files/")
                ? Response.fromResponse(page(200, Templates.message("Signed in", "Your download starts now.",
                        next, "Start the download again", true))).cookie(cookie).build()
                : seeOther(next).cookie(cookie).build();
    }

    @POST
    @Path("/logout")
    @Consumes(MediaType.WILDCARD)
    public Response logout() {
        return seeOther("/view2/login").cookie(cookie("", 0)).build();
    }

    @GET
    @Path("/access")
    public Response accessForm() {
        return page(200, Templates.access("", "", "", ""));
    }

    @POST
    @Path("/access")
    public Response requestAccess(@FormParam("name") String name, @FormParam("email") String email,
                                  @FormParam("reason") String reason, @Context HttpServerRequest request) {
        if (!allowed(request)) {
            return tooManyRequests();
        }
        // One line only: the name appears in the mail to the admins.
        var cleanName = name == null ? "" : name.replaceAll("\\s+", " ").trim();
        var cleanReason = reason == null ? "" : reason.trim();
        var error = cleanName.isEmpty() || cleanName.length() > MAX_NAME ? "Please enter your name."
                : !LoginService.isValidEmail(email) ? "Please enter a valid e-mail address."
                : cleanReason.isEmpty() || cleanReason.length() > MAX_REASON
                ? "Please tell us why you need access (at most " + MAX_REASON + " characters)." : null;
        if (error != null) {
            return page(400, Templates.access(error, cleanName, email == null ? "" : email, cleanReason));
        }
        logins.requestAccess(email, cleanName, cleanReason);
        return page(200, Templates.message("Check your mailbox",
                "We have sent you a mail. Please open the link in it to continue.",
                "/view2/login", "Back to sign-in", false));
    }

    @GET
    @Path("/access/confirm")
    public Response accessConfirmation(@QueryParam("token") String token) {
        return page(200, Templates.confirm("Confirm your request", "/view2/access/confirm",
                token == null ? "" : token, "Submit request"));
    }

    @POST
    @Path("/access/confirm")
    public Response confirmAccess(@FormParam("token") String token) {
        return logins.confirmAccess(token)
                ? page(200, Templates.message("Request submitted",
                        "An administrator will review your request. You will receive a mail with the decision.",
                        "https://www.cohiradia.org", "Back to cohiradia.org", false))
                : page(400, Templates.message("Link not valid",
                        "This link has expired or was already used.", "/view2/access", "Request access", false));
    }

    private boolean allowed(HttpServerRequest request) {
        return logins.allowClient(request.remoteAddress() == null ? "" : request.remoteAddress().hostAddress());
    }

    private static Response tooManyRequests() {
        return page(429, Templates.message("Too many requests", "Please try again in an hour.",
                "/view2/login", "Back to sign-in", false));
    }

    /** Plain header: Response.seeOther() would make it absolute with the host the proxy uses. */
    private static Response.ResponseBuilder seeOther(String target) {
        return Response.status(Response.Status.SEE_OTHER).header("Location", target);
    }

    private NewCookie cookie(String value, int maxAge) {
        return new NewCookie.Builder(AuthMechanism.COOKIE).value(value).path("/").maxAge(maxAge)
                .httpOnly(true).secure(config.publicBaseUrl().startsWith("https:"))
                .sameSite(NewCookie.SameSite.LAX).build();
    }

    /** These pages carry tokens and addresses: not cached, not leaked by Referer, not framed. */
    private static Response page(int status, TemplateInstance template) {
        return Response.status(status).entity(template.render()).type(MediaType.TEXT_HTML + ";charset=UTF-8")
                .header("Cache-Control", "no-store")
                .header("Referrer-Policy", "same-origin")
                .header("X-Frame-Options", "DENY")
                .build();
    }
}
