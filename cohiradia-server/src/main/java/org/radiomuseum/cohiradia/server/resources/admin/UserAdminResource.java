package org.radiomuseum.cohiradia.server.resources.admin;

import io.quarkus.security.identity.SecurityIdentity;
import jakarta.inject.Inject;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.PATCH;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.radiomuseum.cohiradia.server.auth.accessrequest.AccessService;
import org.radiomuseum.cohiradia.server.auth.security.AuthMechanism;
import org.radiomuseum.cohiradia.server.auth.store.AccessRequest;
import org.radiomuseum.cohiradia.server.auth.store.AuthRepository;
import org.radiomuseum.cohiradia.server.auth.store.AuthRepository.UserChange;
import org.radiomuseum.cohiradia.server.auth.store.User;
import org.radiomuseum.cohiradia.server.i18n.Language;

import java.util.List;

/** User management and decisions on access requests. Admin role required, see AccessPolicy. */
@Path("/api/admin")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
public class UserAdminResource {

    public record NewUser(String email, String name, boolean admin, Language language) {
    }

    public record Decision(boolean approve, String comment) {
    }

    @Inject
    AuthRepository repository;

    @Inject
    AccessService access;

    @Inject
    SecurityIdentity identity;

    @GET
    @Path("/users")
    public List<User> getUsers() {
        return repository.users();
    }

    /** Creates a user without a request; an existing (blocked) user is reactivated. */
    @POST
    @Path("/users")
    public User createUser(NewUser user) {
        if (user == null || !AuthRepository.isValidEmail(user.email())) {
            throw new BadRequestException("invalid email");
        }
        var name = user.name() == null || user.name().isBlank() ? user.email().trim() : user.name().trim();
        return access.createUser(user.email(), name, user.admin(),
                user.language() == null ? Language.EN : user.language(), caller());
    }

    /** Absent fields stay unchanged. Nobody can block or demote themselves. */
    @PATCH
    @Path("/users/{id}")
    public Response changeUser(@PathParam("id") long id, UserChange change) {
        if (change == null) {
            throw new BadRequestException("missing body");
        }
        var name = change.name() == null ? null : change.name().trim();
        if (name != null && (name.isEmpty() || name.length() > 100)) {
            throw new BadRequestException("invalid name");
        }
        Long callerId = identity.getAttribute(AuthMechanism.USER_ID);
        if (callerId != null && callerId == id
                && (Boolean.FALSE.equals(change.active()) || Boolean.FALSE.equals(change.admin()))) {
            return Response.status(Response.Status.CONFLICT).entity("{\"error\":\"own account\"}").build();
        }
        try {
            return Response.ok(repository.changeUser(id, new UserChange(change.active(), change.admin(), name, change.language()))
                    .orElseThrow(NotFoundException::new)).build();
        } catch (AuthRepository.LastAdminException e) {
            return Response.status(Response.Status.CONFLICT).entity("{\"error\":\"last active admin\"}").build();
        }
    }

    @GET
    @Path("/access-requests")
    public List<AccessRequest> getRequests() {
        return repository.requests();
    }

    @POST
    @Path("/access-requests/{id}/decision")
    public Response decide(@PathParam("id") long id, Decision decision) {
        if (decision == null) {
            throw new BadRequestException("missing body");
        }
        var comment = decision.comment() == null ? "" : decision.comment().trim();
        return access.decide(id, decision.approve(), caller(), comment)
                .map(request -> Response.ok(request).build())
                .orElseGet(() -> Response.status(Response.Status.CONFLICT)
                        .entity("{\"error\":\"request is not pending\"}").build());
    }

    private String caller() {
        return identity.getPrincipal().getName();
    }
}
