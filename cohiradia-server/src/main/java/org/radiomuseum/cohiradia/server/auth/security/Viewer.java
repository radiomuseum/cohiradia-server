package org.radiomuseum.cohiradia.server.auth.security;

import org.radiomuseum.cohiradia.server.auth.store.AccessRequestRepository;
import org.radiomuseum.cohiradia.server.auth.store.User;
import org.radiomuseum.cohiradia.server.auth.store.UserRepository;

import io.quarkus.security.identity.SecurityIdentity;
import jakarta.enterprise.context.RequestScoped;
import jakarta.inject.Inject;
import jakarta.inject.Named;

/** Who looks at the page, for the navigation in {@code base.html}. */
@Named("viewer")
@RequestScoped
public class Viewer {

    @Inject
    SecurityIdentity identity;

    @Inject
    UserRepository users;

    @Inject
    AccessRequestRepository requests;

    public boolean isSignedIn() {
        return identity.hasRole(AuthMechanism.ROLE_USER);
    }

    public boolean isAdmin() {
        return identity.hasRole(AuthMechanism.ROLE_ADMIN);
    }

    /** Shown next to the menu entry, so that admins notice open requests on every page. */
    public int getPendingRequests() {
        return isAdmin() ? requests.pendingCount() : 0;
    }

    public String getName() {
        Long id = identity.getAttribute(AuthMechanism.USER_ID);
        return id == null ? "" : users.find(id).map(User::name).orElse("");
    }
}
