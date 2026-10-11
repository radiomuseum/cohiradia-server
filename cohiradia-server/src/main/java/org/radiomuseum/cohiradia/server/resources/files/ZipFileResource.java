package org.radiomuseum.cohiradia.server.resources.files;

import io.vertx.core.http.HttpServerResponse;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.HEAD;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.StreamingOutput;
import org.apache.commons.io.IOUtils;
import org.radiomuseum.cohiradia.meta.zip.VirtualZip;

import java.io.BufferedInputStream;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.util.Date;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * The whole recording as zip archive, in two flavors: the legacy on-the-fly stream
 * ({@code /files/wavzip}, not resumable, kept unchanged) and the resumable virtual store-only ZIP
 * ({@code /files/zip}) whose layout is precomputed from the indexed part checksums.
 */
@Path("/files")
public class ZipFileResource extends BaseFileResource {

    @GET
    @Path("wavzip/{id}")
    @Produces("application/zip")
    public Response getWavZip(@PathParam("id") int id, @Context HttpServerResponse response) {
        var descriptor = requireDescriptor(id);

        StreamingOutput stream = output -> {
            try (var out = new ZipOutputStream(output)) {
                out.setLevel(Deflater.NO_COMPRESSION);
                for (var part : descriptor.parts()) {
                    try (var src = new BufferedInputStream(
                            Files.newInputStream(partFile(descriptor, part.name()).toPath(), StandardOpenOption.READ), BUFFER_SIZE)) {
                        out.putNextEntry(new ZipEntry(part.name()));
                        IOUtils.copy(src, out);
                        out.closeEntry();
                    }
                }
            }
            // Only reached when the whole zip (incl. central directory) was streamed without error.
            recordDelivered(response, id, "zip", -1, totalBytes(descriptor));
        };

        return Response.ok(stream)
                .lastModified(lastModified(descriptor))
                .header("Accept-Ranges", "none")
                .header("Content-Disposition", attachment(descriptor.name().toLowerCase() + ".zip"))
                .build();
    }

    /**
     * Headers of {@link #getWavZip} without the body. No Content-Length and no ranges: the zip is
     * generated on the fly (deflate framing, entry headers, central directory), so its exact size
     * is unknown until streamed — and a wrong Content-Length would corrupt downloads.
     */
    @HEAD
    @Path("wavzip/{id}")
    @Produces("application/zip")
    public Response headWavZip(@PathParam("id") int id) {
        var descriptor = requireDescriptor(id);
        requireAllParts(descriptor);
        return Response.ok()
                .lastModified(lastModified(descriptor))
                .header("Accept-Ranges", "none")
                .header("Content-Disposition", attachment(descriptor.name().toLowerCase() + ".zip"))
                .type("application/zip")
                .build();
    }

    /**
     * Resumable zip download of the whole recording as deterministic virtual store-only ZIP
     * (first entry: generated SHA256SUMS.txt). Unlike the legacy {@code /wavzip} stream, the
     * archive layout is precomputed from the indexed part checksums, so Content-Length is exact
     * and any byte range can be served (Range/If-Range with a strong ETag). Only available once
     * all parts carry checksums ({@code POST /api/metadata/index-checksums}), 404 otherwise.
     */
    @GET
    @Path("zip/{id}")
    @Produces("application/zip")
    public Response getZip(@PathParam("id") int id,
                           @HeaderParam("Range") String range, @HeaderParam("If-Range") String ifRange,
                           @Context HttpServerResponse response) {
        var zip = requireVirtualZip(id);
        long total = zip.totalSize();
        var byteRange = ByteRange.resolve(range, ifRange, total, zip.lastModifiedEpochMs(), zip.etag());
        long first = byteRange == null ? 0 : byteRange.start();
        long last = byteRange == null ? total - 1 : byteRange.end();
        boolean complete = byteRange == null || byteRange.completesDownload();

        StreamingOutput stream = output -> {
            zip.write(first, last, output);
            // Only reached when everything requested was streamed without error (a stale source
            // aborts the stream, see VirtualZip). Counted are full responses and resumes that run to
            // the end of the archive, not ranges ending earlier.
            if (complete) {
                recordDelivered(response, id, "zip", -1, total);
            }
        };

        return zipHeaders(partial(stream, byteRange), zip, last - first + 1).build();
    }

    /** Same headers as {@link #getZip} without the body; cheap — the layout lives in memory. */
    @HEAD
    @Path("zip/{id}")
    @Produces("application/zip")
    public Response headZip(@PathParam("id") int id) {
        var zip = requireVirtualZip(id);
        return zipHeaders(Response.ok(), zip, zip.totalSize()).build();
    }

    /** Builds the virtual zip for the recording, or 404 when unknown / not yet indexed. */
    private VirtualZip requireVirtualZip(int id) {
        var descriptor = requireDescriptor(id);
        if (!VirtualZip.isReady(descriptor)) {
            throw new NotFoundException(
                    "Recording %d is not indexed for resumable zip download yet.".formatted(id));
        }
        return VirtualZip.of(descriptor);
    }

    private static Response.ResponseBuilder zipHeaders(Response.ResponseBuilder builder, VirtualZip zip,
                                                       long contentLength) {
        return builder
                .header(HttpHeaders.CONTENT_LENGTH, contentLength)
                .header("Accept-Ranges", "bytes")
                .header(HttpHeaders.ETAG, zip.etag())
                .lastModified(new Date(zip.lastModifiedEpochMs()))
                .header("Content-Disposition", attachment(zip.filename()))
                .type("application/zip");
    }
}
