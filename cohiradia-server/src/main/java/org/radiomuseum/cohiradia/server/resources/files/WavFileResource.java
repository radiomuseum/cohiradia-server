package org.radiomuseum.cohiradia.server.resources.files;

import io.vertx.core.http.HttpServerResponse;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.HEAD;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.StreamingOutput;
import org.apache.commons.io.IOUtils;

import java.io.BufferedInputStream;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;

/** Single wav parts of a recording, resumable via Range/If-Range (206). */
@Path("/files/wav")
public class WavFileResource extends BaseFileResource {

    @GET
    @Path("{id}")
    @Produces(MediaType.APPLICATION_OCTET_STREAM)
    public Response getWav(@PathParam("id") int id, @QueryParam("part") int part,
                           @HeaderParam("Range") String range, @HeaderParam("If-Range") String ifRange,
                           @Context HttpServerResponse response) {
        var descriptor = requireDescriptor(id);
        var recordingPart = requirePart(descriptor, part);
        var file = requireFile(descriptor, recordingPart.name());
        long total = file.length();
        var byteRange = ByteRange.resolve(range, ifRange, total, file.lastModified());
        long first = byteRange == null ? 0 : byteRange.start();
        long count = byteRange == null ? total : byteRange.length();
        boolean complete = byteRange == null || byteRange.completesDownload();

        StreamingOutput stream = output -> {
            try (var src = new BufferedInputStream(
                    Files.newInputStream(file.toPath(), StandardOpenOption.READ), BUFFER_SIZE)) {
                IOUtils.copyLarge(src, output, first, count);
            }
            // Only reached when everything requested was streamed without error. Counted are full
            // responses and resumes that run to the end of the file, not ranges ending earlier.
            if (complete) {
                recordDelivered(response, id, "wav", part, recordingPart.size());
            }
        };

        return fileHeaders(partial(stream, byteRange), count, file.lastModified(), attachment(recordingPart.name()))
                .build();
    }

    /** Same headers as {@link #getWav} — exact size and mtime of the part file — without the body. */
    @HEAD
    @Path("{id}")
    @Produces(MediaType.APPLICATION_OCTET_STREAM)
    public Response headWav(@PathParam("id") int id, @QueryParam("part") int part) {
        var descriptor = requireDescriptor(id);
        var recordingPart = requirePart(descriptor, part);
        var file = requireFile(descriptor, recordingPart.name());
        return fileHeaders(Response.ok(), file.length(), file.lastModified(), attachment(recordingPart.name()))
                .type(MediaType.APPLICATION_OCTET_STREAM)
                .build();
    }
}
