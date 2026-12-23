package org.radiomuseum.cohiradia.server.services;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.radiomuseum.cohiradia.meta.descriptor.RecordingDescriptor;
import org.radiomuseum.cohiradia.meta.descriptor.RecordingPartDescriptor;
import org.radiomuseum.cohiradia.server.ApplicationConfiguration;
import org.radiomuseum.cohiradia.server.auth.session.SignatureService;

import java.io.File;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * Generates Metalink 4 documents (RFC 5854) for a recording: one file entry per wav part with
 * exact size, the indexed SHA-256 (once present) and an absolute URL onto the resumable
 * {@code /files/wav} endpoint, so download managers fetch, verify and resume each part
 * independently.
 */
@ApplicationScoped
public class MetalinkService {

    @Inject
    ApplicationConfiguration config;

    @Inject
    SignatureService signatures;

    /** Suggested download filename for the document. */
    public String filename(RecordingDescriptor descriptor) {
        return descriptor.name().toLowerCase() + ".meta4";
    }

    /** The part URLs are signed for the given user, so download managers need no login. */
    public String generate(RecordingDescriptor descriptor, long userId) {
        var parts = descriptor.parts();
        var files = IntStream.range(0, parts.size())
                .mapToObj(i -> fileEntry(descriptor, parts.get(i),
                        config.publicBaseUrl() + signatures.downloadLink(
                                "/files/wav/" + descriptor.id(), Integer.toString(i), userId)))
                .collect(Collectors.joining("\n"))
                .indent(2);
        return """
                <?xml version="1.0" encoding="UTF-8"?>
                <metalink xmlns="urn:ietf:params:xml:ns:metalink">
                  <generator>cohiradia-server</generator>
                %s</metalink>
                """.formatted(files);
    }

    /** One RFC 5854 file entry; the hash line is only present once the part is indexed. */
    private static String fileEntry(RecordingDescriptor descriptor, RecordingPartDescriptor part, String url) {
        var hash = part.sha256() == null || part.sha256().isBlank()
                ? ""
                : "\n  <hash type=\"sha-256\">%s</hash>".formatted(part.sha256());
        var file = new File(new File(descriptor.basePath()), part.name());
        return """
                <file name="%s">
                  <size>%d</size>%s
                  <url priority="1">%s</url>
                </file>""".formatted(escapeXml(part.name()), file.length(), hash, escapeXml(url));
    }

    private static String escapeXml(String value) {
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&apos;");
    }
}
