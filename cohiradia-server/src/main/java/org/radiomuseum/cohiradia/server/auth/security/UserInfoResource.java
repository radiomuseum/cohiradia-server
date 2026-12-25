package org.radiomuseum.cohiradia.server.auth.security;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.quarkus.security.identity.SecurityIdentity;
import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.radiomuseum.cohiradia.server.ApplicationConfiguration;
import org.radiomuseum.cohiradia.server.auth.store.AuthRepository;

import java.util.List;
import java.util.Optional;

/**
 * Tells the static site who is signed in, so it can show or hide features. Not a security check:
 * access is decided by {@link AccessPolicy} alone. Always 200, being signed out is not an error.
 *
 * <p>The only endpoint that answers cross-origin requests carrying the session cookie, and only for
 * the static site. The browser sends the cookie because both are subdomains of one site.
 */
@Path("/api/userinfo")
public class UserInfoResource {

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record UserInfo(boolean authenticated, String name, List<String> roles) {

        static final UserInfo SIGNED_OUT = new UserInfo(false, null, null);
    }

    @Inject
    SecurityIdentity identity;

    @Inject
    AuthRepository repository;

    @Inject
    ApplicationConfiguration config;

    @GET
    @Produces(MediaType.APPLICATION_JSON)
    public Response userInfo(@HeaderParam("Origin") String origin) {
        var response = Response.ok(currentUser()).header("Cache-Control", "no-store").header("Vary", "Origin");
        if (config.siteOrigin().equalsIgnoreCase(origin)) {
            response.header("Access-Control-Allow-Origin", origin).header("Access-Control-Allow-Credentials", "true");
        }
        return response.build();
    }

    private UserInfo currentUser() {
        return Optional.ofNullable(identity.<Long>getAttribute(AuthMechanism.USER_ID))
                .flatMap(repository::findUser)
                .map(user -> new UserInfo(true, user.name(), identity.getRoles().stream().sorted().toList()))
                .orElse(UserInfo.SIGNED_OUT);
    }
}
