package org.radiomuseum.cohiradia.server.auth.accessrequest;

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
import org.radiomuseum.cohiradia.server.auth.shared.AuthPages;
import org.radiomuseum.cohiradia.server.auth.shared.RateLimiter;
import org.radiomuseum.cohiradia.server.i18n.RequestLanguage;

/** The public form to request access, and the page its confirmation mail links to. */
@Path("/view/access")
@Produces(MediaType.TEXT_HTML)
@Consumes(MediaType.APPLICATION_FORM_URLENCODED)
public class AccessResource {

    /** The first form field that needs correction; the template holds the messages. */
    enum Invalid { NAME, EMAIL, REASON }

    static final int MAX_NAME = 100;
    static final int MAX_REASON = 2000;

    /** Mail links open the confirm page: only its button redeems the token, so mail scanners cannot use it up. */
    @CheckedTemplate(basePath = "AuthPages")
    static class Templates {
        static native TemplateInstance access(Invalid error, String name, String email, String reason,
                                              int maxName, int maxReason);
        static native TemplateInstance accessSent();
        static native TemplateInstance accessConfirm(String token);
        static native TemplateInstance accessSubmitted();
        static native TemplateInstance accessInvalid();
    }

    @Inject
    AccessService access;

    @Inject
    RequestLanguage language;

    @Inject
    AuthPages pages;

    @Inject
    RateLimiter limiter;

    @GET
    public Response form() {
        return form(200, null, "", "", "");
    }

    @POST
    public Response request(@FormParam("name") String name, @FormParam("email") String email,
                            @FormParam("reason") String reason, @Context HttpServerRequest request) {
        if (!limiter.allowClient(request)) {
            return pages.page(429, AuthPages.Templates.tooManyRequests());
        }
        // One line only: the name appears in the mail to the admins.
        var cleanName = name == null ? "" : name.replaceAll("\\s+", " ").trim();
        var cleanReason = reason == null ? "" : reason.trim();
        var error = cleanName.isEmpty() || cleanName.length() > MAX_NAME ? Invalid.NAME
                : !AccessService.isValidEmail(email) ? Invalid.EMAIL
                : cleanReason.isEmpty() || cleanReason.length() > MAX_REASON
                ? Invalid.REASON : null;
        if (error != null) {
            return form(400, error, cleanName, email == null ? "" : email, cleanReason);
        }
        access.request(email, cleanName, cleanReason, language.current());
        return pages.page(200, Templates.accessSent());
    }

    @GET
    @Path("/confirm")
    public Response confirmation(@QueryParam("token") String token) {
        return pages.page(200, Templates.accessConfirm(token == null ? "" : token));
    }

    @POST
    @Path("/confirm")
    public Response confirm(@FormParam("token") String token) {
        return access.confirm(token)
                ? pages.page(200, Templates.accessSubmitted())
                : pages.page(400, Templates.accessInvalid());
    }

    private Response form(int status, Invalid error, String name, String email, String reason) {
        return pages.page(status, Templates.access(error, name, email, reason, MAX_NAME, MAX_REASON));
    }
}
