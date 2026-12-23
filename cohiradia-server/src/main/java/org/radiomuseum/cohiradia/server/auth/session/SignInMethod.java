package org.radiomuseum.cohiradia.server.auth.session;

import java.util.Arrays;
import java.util.Optional;

/**
 * Ways to prove an identity. The method is part of the session cookie, so each one can have its own
 * session lifetime, and removing a method here ends all sessions it created.
 */
public enum SignInMethod {

    MAGIC_LINK("magic-link");

    private final String id;

    SignInMethod(String id) {
        this.id = id;
    }

    /** Stable value in cookies, independent of the constant name. */
    public String id() {
        return id;
    }

    static Optional<SignInMethod> of(String id) {
        return Arrays.stream(values()).filter(method -> method.id.equals(id)).findFirst();
    }
}
