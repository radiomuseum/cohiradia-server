package org.radiomuseum.cohiradia.server.view;

import jakarta.annotation.PostConstruct;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Named;
import lombok.SneakyThrows;

import java.security.MessageDigest;
import java.util.HexFormat;

/**
 * URL of the stylesheet for {@code base.html}. Browsers and Cloudflare cache it for a day, so the URL
 * carries a hash of the content: a changed stylesheet is fetched at once.
 */
@Named("stylesheet")
@ApplicationScoped
public class Stylesheet {

    private static final String PATH = "/view/css/app.css";

    private String link;

    @PostConstruct
    @SneakyThrows
    void init() {
        try (var css = Thread.currentThread().getContextClassLoader().getResourceAsStream("META-INF/resources" + PATH)) {
            var hash = MessageDigest.getInstance("SHA-256").digest(css.readAllBytes());
            link = PATH + "?v=" + HexFormat.of().formatHex(hash, 0, 6);
        }
    }

    public String getLink() {
        return link;
    }
}
