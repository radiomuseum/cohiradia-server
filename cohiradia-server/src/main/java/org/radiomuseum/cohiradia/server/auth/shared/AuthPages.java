package org.radiomuseum.cohiradia.server.auth.shared;

import io.quarkus.qute.CheckedTemplate;
import io.quarkus.qute.TemplateInstance;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.radiomuseum.cohiradia.server.i18n.RequestLanguage;

/** Delivers the public HTML pages around sign-in and access requests, which all live in {@code templates/AuthPages}. */
@ApplicationScoped
public class AuthPages {

    @CheckedTemplate
    public static class Templates {
        public static native TemplateInstance tooManyRequests();
    }

    @Inject
    RequestLanguage language;

    /** These pages carry tokens and addresses: not cached, not leaked by Referer, not framed. */
    public Response page(int status, TemplateInstance template) {
        return Response.status(status).entity(language.render(template)).type(MediaType.TEXT_HTML + ";charset=UTF-8")
                .header("Cache-Control", "no-store")
                .header("Referrer-Policy", "same-origin")
                .header("X-Frame-Options", "DENY")
                .build();
    }
}
