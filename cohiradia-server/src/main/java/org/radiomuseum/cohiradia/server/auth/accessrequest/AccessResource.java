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
import org.radiomuseum.cohiradia.server.auth.store.AuthRepository;
import org.radiomuseum.cohiradia.server.i18n.RequestLanguage;

/** The public form to request access, and the page its confirmation mail links to. */
@Path("/view/access")
@Produces(MediaType.TEXT_HTML)
@Consumes(MediaType.APPLICATION_FORM_URLENCODED)
public class AccessResource {

    /** What the visitor entered, cleaned up. */
    record Input(String name, String email, String reason) {

        static final Input EMPTY = new Input("", "", "");

        static Input of(String name, String email, String reason) {
            // One line only: the name appears in the mail to the admins.
            return new Input(trim(name).replaceAll("\\s+", " "), trim(email), trim(reason));
        }

        Errors errors() {
            return new Errors(name.isEmpty() || name.length() > MAX_NAME,
                    !AuthRepository.isValidEmail(email),
                    reason.isEmpty() || reason.length() > MAX_REASON);
        }

        private static String trim(String value) {
            return value == null ? "" : value.trim();
        }
    }

    /** The form fields that need correction; the template holds the messages. */
    record Errors(boolean name, boolean email, boolean reason) {

        static final Errors NONE = new Errors(false, false, false);

        public boolean any() {
            return name || email || reason;
        }
    }

    static final int MAX_NAME = 100;
    static final int MAX_REASON = 2000;

    /** Mail links open the confirm page: only its button redeems the token, so mail scanners cannot use it up. */
    @CheckedTemplate(basePath = "AuthPages")
    static class Templates {
        static native TemplateInstance access(Errors errors, String name, String email, String reason,
                                              int maxName, int maxReason);
        static native TemplateInstance accessSent(String name, String email, String reason, long validHours);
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
        return form(200, Errors.NONE, Input.EMPTY);
    }

    /** With {@code edit} the form is shown again with its values, to correct a mistyped address. */
    @POST
    public Response request(@FormParam("name") String name, @FormParam("email") String email,
                            @FormParam("reason") String reason, @FormParam("edit") boolean edit,
                            @Context HttpServerRequest request) {
        var input = Input.of(name, email, reason);
        if (edit) {
            return form(200, Errors.NONE, input);
        }
        var errors = input.errors();
        if (errors.any()) {
            return form(400, errors, input);
        }
        if (!limiter.allowClient(request)) {
            return pages.page(429, AuthPages.Templates.tooManyRequests());
        }
        access.request(input.email(), input.name(), input.reason(), language.current());
        return pages.page(200, Templates.accessSent(input.name(), input.email(), input.reason(),
                AccessService.VERIFY_VALIDITY.toHours()));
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

    private Response form(int status, Errors errors, Input input) {
        return pages.page(status, Templates.access(errors, input.name(), input.email(), input.reason(),
                MAX_NAME, MAX_REASON));
    }
}
