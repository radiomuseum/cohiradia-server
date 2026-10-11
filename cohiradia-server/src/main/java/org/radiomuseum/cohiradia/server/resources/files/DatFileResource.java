package org.radiomuseum.cohiradia.server.resources.files;

import io.vertx.core.http.HttpServerResponse;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.HEAD;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.StreamingOutput;
import org.apache.commons.io.IOUtils;
import org.radiomuseum.cohiradia.meta.dat.DatFilename;
import org.radiomuseum.cohiradia.meta.descriptor.RecordingDescriptor;

import java.io.BufferedInputStream;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;

/**
 * All parts of a recording as one dat file (per-part RFCorder header stripped), resumable via
 * Range/If-Range (206) — the range addresses the concatenated logical stream.
 */
@Path("/files/dat")
public class DatFileResource extends BaseFileResource {

    @GET
    @Path("{id}")
    @Produces(MediaType.APPLICATION_OCTET_STREAM)
    public Response getDat(@PathParam("id") int id,
                           @HeaderParam("Range") String range, @HeaderParam("If-Range") String ifRange,
                           @Context HttpServerResponse response) {
        var descriptor = requireDescriptor(id);
        requireAllParts(descriptor);
        long total = datContentLength(descriptor);
        long lastModifiedMillis = lastModified(descriptor).getTime();
        var byteRange = ByteRange.resolve(range, ifRange, total, lastModifiedMillis);
        long first = byteRange == null ? 0 : byteRange.start();
        long count = byteRange == null ? total : byteRange.length();
        boolean complete = byteRange == null || byteRange.completesDownload();

        StreamingOutput stream = output -> {
            long skip = first;       // logical bytes still to skip before the first written byte
            long remaining = count;  // logical bytes still to write
            for (var part : descriptor.parts()) {
                if (remaining == 0) {
                    break;
                }
                long payload = partFile(descriptor, part.name()).length() - DAT_HEADER_BYTES;
                if (skip >= payload) {
                    skip -= payload;
                    continue;
                }
                try (var src = new BufferedInputStream(
                        Files.newInputStream(partFile(descriptor, part.name()).toPath(), StandardOpenOption.READ), BUFFER_SIZE)) {
                    long copied = Math.min(payload - skip, remaining);
                    IOUtils.copyLarge(src, output, DAT_HEADER_BYTES + skip, copied);
                    remaining -= copied;
                    skip = 0;
                }
            }
            // Only reached when everything requested was streamed without error. Counted are full
            // responses and resumes that run to the end of the file, not ranges ending earlier.
            if (complete) {
                recordDelivered(response, id, "dat", -1, totalBytes(descriptor));
            }
        };

        return fileHeaders(partial(stream, byteRange), count, lastModifiedMillis, attachment(DatFilename.generate(descriptor)))
                .build();
    }

    /** Same headers as {@link #getDat} — exact concatenated size after header stripping — without the body. */
    @HEAD
    @Path("{id}")
    @Produces(MediaType.APPLICATION_OCTET_STREAM)
    public Response headDat(@PathParam("id") int id) {
        var descriptor = requireDescriptor(id);
        requireAllParts(descriptor);
        return fileHeaders(Response.ok(), datContentLength(descriptor), lastModified(descriptor).getTime(),
                attachment(DatFilename.generate(descriptor)))
                .type(MediaType.APPLICATION_OCTET_STREAM)
                .build();
    }

    /** Exact number of bytes {@code /dat} delivers: all part files minus the stripped headers. */
    private static long datContentLength(RecordingDescriptor descriptor) {
        return descriptor.parts().stream()
                .mapToLong(part -> requireFile(descriptor, part.name()).length() - DAT_HEADER_BYTES)
                .sum();
    }
}
