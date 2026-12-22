package org.radiomuseum.cohiradia.server.auth;

import io.quarkus.logging.Log;
import io.quarkus.mailer.Mail;
import io.quarkus.mailer.reactive.ReactiveMailer;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.radiomuseum.cohiradia.server.ApplicationConfiguration;

/**
 * Plain-text mails of the login and access-request flow. Sent asynchronously, so response times do
 * not reveal whether an address is known. Mails to unconfirmed addresses contain no text entered
 * by the applicant, otherwise the form could be used to send spam.
 */
@ApplicationScoped
public class AuthMails {

    @Inject
    ReactiveMailer mailer;

    @Inject
    ApplicationConfiguration config;

    public void loginLink(String email, String token) {
        send(email, "Your Cohiradia sign-in link", """
                Hello

                Open this link to sign in to the Cohiradia archive:
                %s

                The link is valid for 15 minutes and works once.
                If you did not request it, you can ignore this message.
                """.formatted(url("/view/login/confirm?token=" + token)));
    }

    public void verifyRequest(String email, String token) {
        send(email, "Confirm your Cohiradia access request", """
                Hello

                Someone requested access to the Cohiradia archive with this address.
                Open this link to confirm the request:
                %s

                The link is valid for 24 hours.
                If this was not you, you can ignore this message.
                """.formatted(url("/view/access/confirm?token=" + token)));
    }

    public void newRequest(String adminEmail, AccessRequest request) {
        send(adminEmail, "Cohiradia: neuer Zugangsantrag", """
                Hallo

                Es liegt ein neuer Zugangsantrag vor.

                Name: %s
                E-Mail: %s

                Begründung:
                %s

                Antrag bearbeiten:
                %s
                """.formatted(request.name(), request.email(), request.reason(), url("/view/admin/users")));
    }

    public void approved(String email) {
        send(email, "Your Cohiradia access is approved", """
                Hello

                You now have access to the Cohiradia archive. Sign in with this e-mail address:
                %s
                """.formatted(url("/view/login")));
    }

    public void alreadyApproved(String email) {
        send(email, "You already have access to Cohiradia", """
                Hello

                Someone requested access to the Cohiradia archive with this address.
                It already has access. Sign in here:
                %s

                If this was not you, you can ignore this message.
                """.formatted(url("/view/login")));
    }

    public void rejected(String email, String comment) {
        send(email, "Your Cohiradia access request", """
                Hello

                Your request for access to the Cohiradia archive was not approved.
                %s""".formatted(comment.isEmpty() ? "" : "\nComment: " + comment + "\n"));
    }

    private String url(String path) {
        return config.publicBaseUrl().replaceAll("/+$", "") + path;
    }

    private void send(String to, String subject, String text) {
        mailer.send(Mail.withText(to, subject, text)).subscribe().with(
                done -> { },
                failure -> Log.errorf(failure, "Sending the mail \"%s\" failed.", subject));
    }
}
