package org.radiomuseum.cohiradia.server.view;

import io.quarkus.qute.CheckedTemplate;
import io.quarkus.qute.TemplateInstance;
import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.radiomuseum.cohiradia.server.auth.store.AccessRequest;
import org.radiomuseum.cohiradia.server.auth.store.AccessRequest.Status;
import org.radiomuseum.cohiradia.server.auth.store.AuthRepository;
import org.radiomuseum.cohiradia.server.auth.store.User;
import org.radiomuseum.cohiradia.server.i18n.RequestLanguage;

import java.util.List;

/** Admin page for access requests and users; its buttons call {@code /api/admin}. */
@Path("/view/admin/users")
public class UserAdminViewResource {

    @Inject
    AuthRepository repository;

    @Inject
    RequestLanguage language;

    @CheckedTemplate
    public static class Templates {
        public static native TemplateInstance users(List<AccessRequest> pending, List<AccessRequest> decided, List<User> users);
    }

    @GET
    @Produces(MediaType.TEXT_HTML)
    public Response getUsers() {
        var requests = repository.requests();
        return Response.ok(language.render(Templates.users(
                        requests.stream().filter(r -> r.status() == Status.PENDING).toList(),
                        requests.stream().filter(r -> r.status() != Status.PENDING).toList(),
                        repository.users())), MediaType.TEXT_HTML + ";charset=UTF-8")
                .header("Cache-Control", "no-store")
                .header("X-Frame-Options", "DENY")
                .build();
    }
}
