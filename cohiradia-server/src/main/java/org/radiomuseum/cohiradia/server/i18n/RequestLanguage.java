package org.radiomuseum.cohiradia.server.i18n;

import io.quarkus.qute.TemplateInstance;
import io.vertx.core.http.HttpMethod;
import io.vertx.ext.web.LanguageHeader;
import io.vertx.ext.web.RoutingContext;
import jakarta.enterprise.context.RequestScoped;
import jakarta.inject.Inject;
import jakarta.inject.Named;
import org.radiomuseum.cohiradia.server.ApplicationConfiguration;

import java.util.Arrays;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * Language of the current request: {@code ?lang=de|en}, then the cookie an earlier {@code lang}
 * parameter has set ({@link LanguageCookieFilter}), then the browser's Accept-Language, else
 * English. Pages must be rendered with {@link #render}; {@code base.html} reads this bean for the
 * language switch.
 */
@Named("language")
@RequestScoped
public class RequestLanguage {

    static final String PARAMETER = "lang";
    static final String COOKIE = "cohiradia_lang";

    @Inject
    RoutingContext context;

    @Inject
    ApplicationConfiguration config;

    public Language current() {
        return requested()
                .or(() -> Optional.ofNullable(context.request().getCookie(COOKIE))
                        .flatMap(cookie -> Language.of(cookie.getValue())))
                .or(() -> context.acceptableLanguages().stream().map(LanguageHeader::tag)
                        .flatMap(tag -> Language.of(tag.toLowerCase()).stream()).findFirst())
                .orElse(Language.EN);
    }

    /** The language explicitly asked for by this URL. */
    Optional<Language> requested() {
        return Language.of(context.queryParams().get(PARAMETER));
    }

    public String render(TemplateInstance template) {
        return template.setAttribute(TemplateInstance.LOCALE, current().locale()).render();
    }

    // ---------- Used by base.html ----------

    public String getCode() {
        return current().code();
    }

    public String getGermanLink() {
        return link(Language.DE);
    }

    public String getEnglishLink() {
        return link(Language.EN);
    }

    /** Start page of the static site in this language, ending with a slash. */
    public String getSiteLink() {
        return config.siteOrigin() + "/" + getCode() + "/";
    }

    /** The current page in the given language; for the result of a form that is the form itself. */
    private String link(Language language) {
        boolean get = context.request().method() == HttpMethod.GET;
        var page = get ? withoutLanguage(context.request().uri())
                : context.normalizedPath().replaceFirst("/confirm$", "");
        return page + (page.contains("?") ? "&" : "?") + PARAMETER + "=" + language.code();
    }

    /** The URI without its language parameter. */
    public static String withoutLanguage(String uri) {
        int start = uri.indexOf('?');
        if (start < 0) {
            return uri;
        }
        var query = Arrays.stream(uri.substring(start + 1).split("&"))
                .filter(parameter -> !parameter.isEmpty() && !parameter.startsWith(PARAMETER + "="))
                .collect(Collectors.joining("&"));
        return uri.substring(0, start) + (query.isEmpty() ? "" : "?" + query);
    }
}
