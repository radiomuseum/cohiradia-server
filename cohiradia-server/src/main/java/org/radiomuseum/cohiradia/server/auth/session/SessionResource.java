package org.radiomuseum.cohiradia.server.auth.session;

import jakarta.inject.Inject;
import jakarta.ws.rs.FormParam;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.core.Response;

@Path("/view/logout")
public class SessionResource {

    @Inject
    SessionService sessions;

    /** Somebody opened or reloaded the address: shows whether they are still signed in, but changes nothing. */
    @GET
    public Response opened() {
        return Response.status(Response.Status.SEE_OTHER).header("Location", SessionService.START_PAGE).build();
    }

    @POST
    public Response signOut(@FormParam("next") String next) {
        return sessions.signOut(next);
    }
}
