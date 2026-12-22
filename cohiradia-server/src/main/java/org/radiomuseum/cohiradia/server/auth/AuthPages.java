package org.radiomuseum.cohiradia.server.auth;

import io.quarkus.qute.CheckedTemplate;
import io.quarkus.qute.TemplateInstance;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

/** The public HTML pages around sign-in and access requests. */
final class AuthPages {

    @CheckedTemplate
    static class Templates {
        static native TemplateInstance login(String next);
        static native TemplateInstance access(String error, String name, String email, String reason);
        static native TemplateInstance confirm(String title, String action, String token, String button, Long rememberDays);
        static native TemplateInstance message(String title, String text, String link, String linkText, boolean forward);
    }

    private AuthPages() {
    }

    static Response login(String next) {
        return page(200, Templates.login(SessionService.isLocalTarget(next) ? next : ""));
    }

    static Response access(int status, String error, String name, String email, String reason) {
        return page(status, Templates.access(error, name, email, reason));
    }

    /**
     * Page behind a mail link: only its button redeems the token, so mail scanners cannot use it up.
     * With rememberDays it offers to keep the user signed in, null hides that choice.
     */
    static Response confirm(String title, String action, String token, String button, Long rememberDays) {
        return page(200, Templates.confirm(title, action, token == null ? "" : token, button, rememberDays));
    }

    static Response message(int status, String title, String text, String link, String linkText, boolean forward) {
        return page(status, Templates.message(title, text, link, linkText, forward));
    }

    static Response message(int status, String title, String text, String link, String linkText) {
        return message(status, title, text, link, linkText, false);
    }

    static Response tooManyRequests() {
        return message(429, "Too many requests", "Please try again in an hour.", "/view/login", "Back to sign-in");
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
