package org.radiomuseum.cohiradia.server.resources.admin;

import io.quarkus.logging.Log;
import jakarta.annotation.Priority;
import jakarta.inject.Inject;
import jakarta.ws.rs.Priorities;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerRequestFilter;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.ext.Provider;
import org.radiomuseum.cohiradia.server.ApplicationConfiguration;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * Rejects every {@link AdminAccess} request whose {@code X-Admin-Token} header does not match the
 * configured {@code rmorg.admin.token}. Fail-closed: with no token configured, all admin requests
 * are rejected (and the reason logged), so a missing config entry can never silently expose the
 * operational endpoints. Comparison is constant-time.
 */
@AdminAccess
@Provider
@Priority(Priorities.AUTHENTICATION)
public class AdminTokenFilter implements ContainerRequestFilter {

    public static final String HEADER = "X-Admin-Token";

    @Inject
    ApplicationConfiguration config;

    @Override
    public void filter(ContainerRequestContext context) {
        var expected = config.adminToken();
        if (expected == null || expected.isBlank()) {
            Log.warn("Admin request rejected: no rmorg.admin.token configured (fail-closed).");
            abort(context);
            return;
        }
        var provided = context.getHeaderString(HEADER);
        if (provided == null || !MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8), provided.getBytes(StandardCharsets.UTF_8))) {
            abort(context);
        }
    }

    private static void abort(ContainerRequestContext context) {
        context.abortWith(Response.status(Response.Status.UNAUTHORIZED)
                .entity("{\"error\":\"missing or invalid " + HEADER + "\"}")
                .build());
    }
}
