package org.radiomuseum.cohiradia.server.auth;

import io.quarkus.qute.CheckedTemplate;
import io.quarkus.qute.TemplateInstance;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.radiomuseum.cohiradia.server.i18n.RequestLanguage;

/** The public HTML pages around sign-in and access requests; texts in the templates and message files. */
@ApplicationScoped
class AuthPages {

    /**
     * The confirm pages are what mail links open: only their button redeems the token, so mail
     * scanners cannot use it up.
     */
    @CheckedTemplate
    static class Templates {
        static native TemplateInstance login(String next);
        static native TemplateInstance loginSent(long validMinutes);
        static native TemplateInstance loginConfirm(String token, long rememberDays);
        static native TemplateInstance loginInvalid();
        static native TemplateInstance downloadStarting(String link);
        static native TemplateInstance access(AccessResource.Invalid error, String name, String email, String reason,
                                              int maxName, int maxReason);
        static native TemplateInstance accessSent();
        static native TemplateInstance accessConfirm(String token);
        static native TemplateInstance accessSubmitted();
        static native TemplateInstance accessInvalid();
        static native TemplateInstance tooManyRequests();
    }

    @Inject
    RequestLanguage language;

    /** These pages carry tokens and addresses: not cached, not leaked by Referer, not framed. */
    Response page(int status, TemplateInstance template) {
        return Response.status(status).entity(language.render(template)).type(MediaType.TEXT_HTML + ";charset=UTF-8")
                .header("Cache-Control", "no-store")
                .header("Referrer-Policy", "same-origin")
                .header("X-Frame-Options", "DENY")
                .build();
    }
}
