package org.radiomuseum.cohiradia.server.resources.files;

import io.vertx.core.http.HttpServerResponse;
import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.StreamingOutput;
import org.apache.commons.io.IOUtils;
import org.radiomuseum.cohiradia.meta.torrent.TorrentFile;
import org.radiomuseum.cohiradia.server.ApplicationConfiguration;
import org.radiomuseum.cohiradia.server.services.ChecksumIndexService;

import java.io.BufferedInputStream;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;

/**
 * BitTorrent distribution of a recording: {@code /files/torrent/{id}} serves the pregenerated
 * metainfo file (created by the checksum indexer — piece hashing needs a full read pass), and
 * {@code /files/ws/{id}/{name}/{file}} is the matching BEP-19 web seed: clients resolve
 * {@code url-list + <name>/<file>} and fetch ranges directly from this server, which thereby acts
 * as the initial seed without any dedicated seeder process.
 */
@Path("/files")
public class TorrentResource extends BaseFileResource {

    @Inject
    ApplicationConfiguration config;

    /** Both endpoints are 404 unless {@code rmorg.torrent.enabled} is set. */
    private void requireEnabled() {
        if (!config.torrentEnabled()) {
            throw new NotFoundException("Torrent distribution is disabled.");
        }
    }

    @GET
    @Path("torrent/{id}")
    @Produces("application/x-bittorrent")
    public Response getTorrent(@PathParam("id") int id) {
        requireEnabled();
        var descriptor = requireDescriptor(id);
        var torrent = new File(cache.getDescriptorDir(id), ChecksumIndexService.TORRENT_FILENAME);
        if (!torrent.isFile()) {
            throw new NotFoundException(
                    "Recording %d has no torrent yet (run the checksum indexer).".formatted(id));
        }
        return Response.ok((StreamingOutput) output -> Files.copy(torrent.toPath(), output))
                .header("Content-Disposition", attachment(TorrentFile.name(descriptor).toLowerCase() + ".torrent"))
                .build();
    }

    /**
     * Web seed lookup by torrent path ({@code <torrent name>/<part file>}), resumable via Range —
     * BitTorrent clients fetch piece-sized ranges from here. Complete single-file deliveries are
     * counted as wav downloads.
     */
    @GET
    @Path("ws/{id}/{dir}/{file}")
    @Produces(MediaType.APPLICATION_OCTET_STREAM)
    public Response getWebSeedFile(@PathParam("id") int id, @PathParam("dir") String dir,
                                   @PathParam("file") String fileName,
                                   @HeaderParam("Range") String range, @HeaderParam("If-Range") String ifRange,
                                   @Context HttpServerResponse response) {
        requireEnabled();
        var descriptor = requireDescriptor(id);
        if (!TorrentFile.name(descriptor).equals(dir)) {
            throw new NotFoundException("Unknown torrent directory: " + dir);
        }
        int partIndex = -1;
        for (int i = 0; i < descriptor.parts().size(); i++) {
            if (descriptor.parts().get(i).name().equals(fileName)) {
                partIndex = i;
                break;
            }
        }
        if (partIndex < 0) {
            throw new NotFoundException("Unknown part file: " + fileName);
        }
        var recordingPart = descriptor.parts().get(partIndex);
        var file = requireFile(descriptor, recordingPart.name());
        long total = file.length();
        var byteRange = ByteRange.resolve(range, ifRange, total, file.lastModified());
        long first = byteRange == null ? 0 : byteRange.start();
        long count = byteRange == null ? total : byteRange.length();
        boolean complete = byteRange == null || byteRange.coversEverything();
        int part = partIndex;

        StreamingOutput stream = output -> {
            try (var src = new BufferedInputStream(
                    Files.newInputStream(file.toPath(), StandardOpenOption.READ), BUFFER_SIZE)) {
                IOUtils.copyLarge(src, output, first, count);
            }
            if (complete) {
                recordDelivered(response, id, "wav", part, recordingPart.size());
            }
        };

        return fileHeaders(partial(stream, byteRange), count, file.lastModified(), attachment(recordingPart.name()))
                .build();
    }
}
