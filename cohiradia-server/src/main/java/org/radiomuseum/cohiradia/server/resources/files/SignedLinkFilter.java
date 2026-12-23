package org.radiomuseum.cohiradia.server.resources.files;

import io.quarkus.security.identity.SecurityIdentity;
import jakarta.inject.Inject;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerRequestFilter;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.ext.Provider;
import org.radiomuseum.cohiradia.server.auth.security.AuthMechanism;
import org.radiomuseum.cohiradia.server.auth.session.SignatureService;

import java.util.regex.Pattern;

/**
 * Sends signed-in users from a plain download URL to its signed, time-limited variant. That URL
 * works without the session, so it can be handed to a download manager and resumed there.
 */
@Provider
public class SignedLinkFilter implements ContainerRequestFilter {

    private static final Pattern DOWNLOAD = Pattern.compile("/files/(wav|dat|zip|wavzip)/\\d{1,9}");

    @Inject
    SecurityIdentity identity;

    @Inject
    SignatureService signatures;

    @Override
    public void filter(ContainerRequestContext context) {
        var path = context.getUriInfo().getRequestUri().getPath();
        if (!DOWNLOAD.matcher(path).matches() || identity.hasRole(AuthMechanism.ROLE_SIGNED_LINK)) {
            return;
        }
        Long userId = identity.getAttribute(AuthMechanism.USER_ID);
        if (userId == null) {
            context.abortWith(Response.status(Response.Status.UNAUTHORIZED).build());
            return;
        }
        var part = context.getUriInfo().getQueryParameters().getFirst("part");
        // A wav without part means the first one; anything but a number would only end in a 404.
        var signedPart = part != null && part.matches("\\d{1,9}") ? part : null;
        context.abortWith(Response.status(Response.Status.FOUND)
                // Set as plain header: location() would make it absolute with the host the proxy uses.
                .header("Location", signatures.downloadLink(path, signedPart, userId))
                .header("Cache-Control", "no-store")
                .build());
    }
}
