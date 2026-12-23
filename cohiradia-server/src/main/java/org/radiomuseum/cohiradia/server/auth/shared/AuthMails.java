package org.radiomuseum.cohiradia.server.auth.shared;

import io.quarkus.logging.Log;
import io.quarkus.mailer.Mail;
import io.quarkus.mailer.reactive.ReactiveMailer;
import io.quarkus.qute.CheckedTemplate;
import io.quarkus.qute.TemplateInstance;
import io.quarkus.qute.i18n.Localized;
import io.quarkus.qute.i18n.MessageBundles;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.radiomuseum.cohiradia.server.ApplicationConfiguration;
import org.radiomuseum.cohiradia.server.auth.store.AccessRequest;
import org.radiomuseum.cohiradia.server.auth.store.User;
import org.radiomuseum.cohiradia.server.i18n.Language;
import org.radiomuseum.cohiradia.server.i18n.Messages;

import java.time.Duration;
import java.util.function.Function;

/**
 * Plain-text mails of the login and access-request flow, texts in {@code templates/AuthMails}. Sent
 * asynchronously, so response times do not reveal whether an address is known. Mails to unconfirmed
 * addresses contain no text entered by the applicant, otherwise the form could be used to send spam.
 */
@ApplicationScoped
public class AuthMails {

    @CheckedTemplate
    static class Templates {
        static native TemplateInstance loginLink(Language language, String link, long validMinutes);
        static native TemplateInstance verifyRequest(Language language, String link, long validHours);
        static native TemplateInstance newRequest(Language language, AccessRequest request, String link);
        static native TemplateInstance approved(Language language, String link);
        static native TemplateInstance alreadyApproved(Language language, String link);
        static native TemplateInstance rejected(Language language, String comment);
    }

    @Inject
    ReactiveMailer mailer;

    @Inject
    ApplicationConfiguration config;

    public void loginLink(String email, Language language, String token, Duration validity) {
        send(email, language, Messages::mailLoginLink,
                Templates.loginLink(language, url("/view/login/confirm?token=" + token), validity.toMinutes()));
    }

    public void verifyRequest(String email, Language language, String token, Duration validity) {
        send(email, language, Messages::mailVerifyRequest,
                Templates.verifyRequest(language, url("/view/access/confirm?token=" + token), validity.toHours()));
    }

    public void newRequest(User admin, AccessRequest request) {
        send(admin.email(), admin.language(), Messages::mailNewRequest, Templates.newRequest(admin.language(), request, url("/view/admin/users")));
    }

    public void approved(String email, Language language) {
        send(email, language, Messages::mailApproved,
                Templates.approved(language, url("/view/login")));
    }

    public void alreadyApproved(String email, Language language) {
        send(email, language, Messages::mailAlreadyApproved,
                Templates.alreadyApproved(language, url("/view/login")));
    }

    public void rejected(String email, Language language, String comment) {
        send(email, language, Messages::mailRejected,
                Templates.rejected(language, comment));
    }

    private String url(String path) {
        return config.publicBaseUrl().replaceAll("/+$", "") + path;
    }

    private void send(String to, Language language, Function<Messages, String> subjectText, TemplateInstance text) {
        var subject = subjectText.apply(MessageBundles.get(Messages.class, Localized.Literal.of(language.code())));
        mailer.send(Mail.withText(to, subject, text.render())).subscribe().with(
                done -> { },
                failure -> Log.errorf(failure, "Sending the mail \"%s\" failed.", subject));
    }
}
