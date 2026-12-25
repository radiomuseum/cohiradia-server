package org.radiomuseum.cohiradia.server;

import jakarta.enterprise.context.Dependent;
import jakarta.inject.Inject;
import lombok.Getter;
import lombok.experimental.Accessors;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.io.File;
import java.time.Duration;
import java.util.Optional;

@Getter
@Accessors(fluent = true)
@Dependent
public class ApplicationConfiguration {

    @Inject
    @ConfigProperty(name = "rmorg.meta.base")
    File basePathMetadata;

    @Inject
    @ConfigProperty(name = "rmorg.descriptor.base")
    File basePathDescriptor;

    @Inject
    @ConfigProperty(name = "rmorg.storage.base", defaultValue = "./cohistore")
    File basePathStorage;

    @Inject
    @ConfigProperty(name = "rmorg.stats.log", defaultValue = "./download-stats.jsonl")
    File statsLog;

    /** Public base URL of this server, used wherever absolute URLs are generated (e.g. metalinks). */
    @Inject
    @ConfigProperty(name = "rmorg.public.base-url", defaultValue = "https://archive.cohiradia.org")
    String publicBaseUrl;

    /**
     * Shared secret for the {@code /api/admin} endpoints (sent as {@code X-Admin-Token} header).
     * Absent means fail-closed: every admin request is rejected until a token is configured.
     * (Optional, because SmallRye treats an empty String default as null and would fail startup.)
     */
    @Inject
    @ConfigProperty(name = "rmorg.admin.token")
    Optional<String> adminToken;

    /**
     * Optional tracker announce URL for generated torrents. Absent (the default) produces
     * trackerless torrents — clients find peers via DHT/PEX, and the HTTP web seed works either way.
     */
    @Inject
    @ConfigProperty(name = "rmorg.torrent.announce")
    Optional<String> torrentAnnounce;

    /**
     * Torrent distribution switch, off by default: a torrent hands the recording to anonymous
     * peers, which bypasses the access control of the download endpoints.
     */
    @Inject
    @ConfigProperty(name = "rmorg.torrent.enabled", defaultValue = "false")
    boolean torrentEnabled;

    /** SQLite file holding users, access requests and one-time tokens. Must be part of the backup. */
    @Inject
    @ConfigProperty(name = "rmorg.auth.db", defaultValue = "./cohiradia-auth.db")
    File authDb;

    /**
     * Optional HMAC key for session cookies and download links. Absent means a random key is
     * generated once and kept in the auth database. Changing it invalidates all sessions and links.
     */
    @Inject
    @ConfigProperty(name = "rmorg.auth.secret")
    Optional<String> authSecret;

    /** E-mail that becomes admin at startup as long as no active admin exists. */
    @Inject
    @ConfigProperty(name = "rmorg.auth.initial-admin")
    Optional<String> initialAdmin;

    /** Session lifetime without "keep me signed in"; the cookie also ends with the browser. */
    @Inject
    @ConfigProperty(name = "rmorg.auth.session-lifetime", defaultValue = "PT12H")
    Duration sessionLifetime;

    /** Session lifetime with "keep me signed in". The login page states it in days. */
    @Inject
    @ConfigProperty(name = "rmorg.auth.remembered-session-lifetime", defaultValue = "P30D")
    Duration rememberedSessionLifetime;

    @Inject
    @ConfigProperty(name = "rmorg.auth.download-link-lifetime", defaultValue = "PT24H")
    Duration downloadLinkLifetime;

    /**
     * The static site (Hugo) that links here. It may read {@code /api/userinfo} with the session
     * cookie, sign users out and is a valid target after sign-in and sign-out. Must share the
     * registrable domain with {@link #publicBaseUrl}, otherwise browsers withhold the cookie.
     */
    @Inject
    @ConfigProperty(name = "rmorg.site.base-url", defaultValue = "https://www.cohiradia.org")
    String siteBaseUrl;

    /** The public base URL without trailing slash, as browsers send it in {@code Origin}. */
    public String publicOrigin() {
        return publicBaseUrl.replaceAll("/+$", "");
    }

    /** {@link #siteBaseUrl} as browsers send it in the Origin header. */
    public String siteOrigin() {
        return siteBaseUrl.replaceAll("/+$", "");
    }

}
