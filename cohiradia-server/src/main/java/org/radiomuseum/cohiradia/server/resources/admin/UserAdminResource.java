package org.radiomuseum.cohiradia.server.resources.admin;

import io.quarkus.security.identity.SecurityIdentity;
import jakarta.inject.Inject;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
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
import org.radiomuseum.cohiradia.server.auth.store.AccessRequestRepository;
import org.radiomuseum.cohiradia.server.auth.store.EmailAddress;
import org.radiomuseum.cohiradia.server.auth.store.User;
import org.radiomuseum.cohiradia.server.auth.store.UserRepository;
import org.radiomuseum.cohiradia.server.auth.store.UserRepository.UserChange;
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
    UserRepository users;

    @Inject
    AccessRequestRepository requests;

    @Inject
    AccessService access;

    @Inject
    SecurityIdentity identity;

    @GET
    @Path("/users")
    public List<User> getUsers() {
        return users.all();
    }

    /** Creates a user without a request; an existing (blocked) user is reactivated. */
    @POST
    @Path("/users")
    public User createUser(NewUser user) {
        if (user == null || !EmailAddress.isValid(user.email())) {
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
        boolean takesRights = Boolean.FALSE.equals(change.active()) || Boolean.FALSE.equals(change.admin());
        if (takesRights && isCaller(id)) {
            return conflict("own account");
        }
        try {
            return Response.ok(users.change(id, new UserChange(change.active(), change.admin(), name, change.language()))
                    .orElseThrow(NotFoundException::new)).build();
        } catch (UserRepository.LastAdminException e) {
            return conflict("last active admin");
        }
    }

    /** Deletes the user and the access requests of the address for good. Nobody can delete themselves. */
    @DELETE
    @Path("/users/{id}")
    public Response deleteUser(@PathParam("id") long id) {
        if (isCaller(id)) {
            return conflict("own account");
        }
        try {
            access.deleteUser(id).orElseThrow(NotFoundException::new);
            return Response.noContent().build();
        } catch (UserRepository.LastAdminException e) {
            return conflict("last active admin");
        }
    }

    @GET
    @Path("/access-requests")
    public List<AccessRequest> getRequests() {
        return requests.all();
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
                .orElseGet(() -> conflict("request is not pending"));
    }

    private static Response conflict(String error) {
        return Response.status(Response.Status.CONFLICT).entity("{\"error\":\"" + error + "\"}").build();
    }

    private boolean isCaller(long userId) {
        Long callerId = identity.getAttribute(AuthMechanism.USER_ID);
        return callerId != null && callerId == userId;
    }

    private String caller() {
        return identity.getPrincipal().getName();
    }
}
