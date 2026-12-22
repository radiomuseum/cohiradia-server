package org.radiomuseum.cohiradia.server.i18n;

import jakarta.inject.Inject;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerResponseContext;
import jakarta.ws.rs.container.ContainerResponseFilter;
import jakarta.ws.rs.ext.Provider;

/** Remembers the language chosen with {@code ?lang=} on a page for the following requests. */
@Provider
public class LanguageCookieFilter implements ContainerResponseFilter {

    @Inject
    RequestLanguage language;

    @Override
    public void filter(ContainerRequestContext request, ContainerResponseContext response) {
        if (request.getUriInfo().getRequestUri().getPath().startsWith("/view/")) {
            language.requested().ifPresent(chosen -> response.getHeaders().add("Set-Cookie",
                    "%s=%s; Path=/; Max-Age=31536000; SameSite=Lax".formatted(RequestLanguage.COOKIE, chosen.code())));
        }
    }
}
