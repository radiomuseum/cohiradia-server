package org.radiomuseum.cohiradia.server;

import jakarta.enterprise.context.Dependent;
import jakarta.inject.Inject;
import lombok.Getter;
import lombok.experimental.Accessors;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.io.File;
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
    @ConfigProperty(name = "rmorg.public.base-url", defaultValue = "https://cohiradia.radiomuseum.org")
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

}
