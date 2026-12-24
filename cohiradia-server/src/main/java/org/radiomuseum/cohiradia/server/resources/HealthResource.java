package org.radiomuseum.cohiradia.server.resources;

import io.quarkus.logging.Log;
import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.radiomuseum.cohiradia.server.auth.store.AuthRepository;
import org.radiomuseum.cohiradia.server.repositories.MetadataCache;

import java.io.File;
import java.util.function.BooleanSupplier;

/**
 * For Docker and external monitoring: 200 when the service can do its work, otherwise 503. Public,
 * so it only names the failing part; the reason is in the log.
 */
@Path("/api/health")
public class HealthResource {

    public record Health(String status, boolean database, boolean recordings) {
    }

    @Inject
    AuthRepository repository;

    @Inject
    MetadataCache cache;

    @GET
    @Produces(MediaType.APPLICATION_JSON)
    public Response health() {
        var database = check("database", repository::isAvailable);
        var recordings = check("recordings", this::recordingsReachable);
        var up = database && recordings;
        return Response.status(up ? 200 : 503).entity(new Health(up ? "UP" : "DOWN", database, recordings))
                .header("Cache-Control", "no-store").build();
    }

    /** False when the drive with the recordings is missing, now or when the service started. */
    private boolean recordingsReachable() {
        return cache.getAll().findAny().isEmpty()
                || cache.getAllDescriptors().anyMatch(descriptor -> new File(descriptor.basePath()).isDirectory());
    }

    private static boolean check(String name, BooleanSupplier check) {
        try {
            if (check.getAsBoolean()) {
                return true;
            }
            Log.errorf("Health check failed: %s.", name);
        } catch (RuntimeException e) {
            Log.errorf(e, "Health check failed: %s.", name);
        }
        return false;
    }
}
