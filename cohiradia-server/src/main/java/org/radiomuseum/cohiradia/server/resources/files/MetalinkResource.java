package org.radiomuseum.cohiradia.server.resources.files;

import io.quarkus.security.identity.SecurityIdentity;
import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Response;
import org.radiomuseum.cohiradia.server.auth.security.AuthMechanism;
import org.radiomuseum.cohiradia.server.services.MetalinkService;

/**
 * Metalink 4 document (RFC 5854) listing every wav part of the recording as an individual
 * download for download managers; generation lives in {@link MetalinkService}.
 */
@Path("/files/metalink")
public class MetalinkResource extends BaseFileResource {

    @Inject
    MetalinkService metalink;

    @Inject
    SecurityIdentity identity;

    @GET
    @Path("{id}")
    @Produces("application/metalink4+xml")
    public Response getMetalink(@PathParam("id") int id) {
        var descriptor = requireDescriptor(id);
        requireAllParts(descriptor);
        return Response.ok(metalink.generate(descriptor, identity.<Long>getAttribute(AuthMechanism.USER_ID)))
                .header("Content-Disposition", attachment(metalink.filename(descriptor)))
                .build();
    }
}
