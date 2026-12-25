package org.radiomuseum.cohiradia.server.view;

import io.quarkus.qute.CheckedTemplate;
import io.quarkus.qute.TemplateInstance;
import io.quarkus.security.identity.SecurityIdentity;
import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.radiomuseum.cohiradia.server.auth.security.AuthMechanism;
import org.radiomuseum.cohiradia.server.auth.store.AccessRequest;
import org.radiomuseum.cohiradia.server.auth.store.AccessRequest.Status;
import org.radiomuseum.cohiradia.server.auth.store.AccessRequestRepository;
import org.radiomuseum.cohiradia.server.auth.store.User;
import org.radiomuseum.cohiradia.server.auth.store.UserRepository;
import org.radiomuseum.cohiradia.server.i18n.RequestLanguage;

import java.util.Comparator;
import java.util.List;

/** Admin page for access requests and users; its buttons call {@code /api/admin}. */
@Path("/view/admin/users")
public class UserAdminViewResource {

    /** With fewer users the list is quicker to read than to search. */
    private static final int SEARCH_FROM = 10;

    @Inject
    UserRepository users;

    @Inject
    AccessRequestRepository requests;

    @Inject
    RequestLanguage language;

    @Inject
    SecurityIdentity identity;

    /** The user looking at the page is marked and cannot be blocked, demoted or deleted there. */
    public record UserRow(User user, boolean self, String createdBy) {
    }

    /** A decided request with the name of the admin instead of the address. */
    public record DecidedRow(AccessRequest request, String decidedBy) {
    }

    @CheckedTemplate
    public static class Templates {
        public static native TemplateInstance users(List<AccessRequest> pending, List<DecidedRow> decided,
                                                    List<UserRow> users, boolean searchable);
    }

    @GET
    @Produces(MediaType.TEXT_HTML)
    public Response getUsers() {
        var confirmed = requests.all();
        Long viewer = identity.getAttribute(AuthMechanism.USER_ID);
        var rows = users.all().stream()
                .sorted(Comparator.comparing(User::name, String.CASE_INSENSITIVE_ORDER))
                .map(user -> new UserRow(user, viewer != null && viewer == user.id(), nameOf(user.createdBy()))).toList();
        return Response.ok(language.render(Templates.users(
                        confirmed.stream().filter(r -> r.status() == Status.PENDING).toList(),
                        confirmed.stream().filter(r -> r.status() != Status.PENDING)
                                .map(r -> new DecidedRow(r, nameOf(r.decidedBy()))).toList(),
                        rows, rows.size() >= SEARCH_FROM)), MediaType.TEXT_HTML + ";charset=UTF-8")
                .header("Cache-Control", "no-store")
                .header("X-Frame-Options", "DENY")
                .build();
    }

    /** Actors are stored as e-mail addresses, or as a technical name that tags/actor.html translates. */
    private String nameOf(String actor) {
        return actor == null ? "" : users.find(actor).map(User::name).orElse(actor);
    }
}
