package org.radiomuseum.cohiradia.server.resources.files;

import io.vertx.core.http.HttpServerResponse;
import jakarta.inject.Inject;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.StreamingOutput;
import org.radiomuseum.cohiradia.meta.descriptor.RecordingDescriptor;
import org.radiomuseum.cohiradia.meta.descriptor.RecordingPartDescriptor;
import org.radiomuseum.cohiradia.server.repositories.DownloadStatsRepository;
import org.radiomuseum.cohiradia.server.repositories.MetadataCache;

import java.io.File;
import java.util.Date;

/**
 * Shared plumbing of the download endpoints: descriptor/part/file lookups that turn missing data
 * into 404s, download-header building and the 200-vs-206 response split. The endpoint families
 * themselves live in one resource class each (single responsibility): {@link WavFileResource},
 * {@link DatFileResource}, {@link ZipFileResource}, {@link MetalinkResource}.
 */
abstract class BaseFileResource {

    static final int BUFFER_SIZE = 8192 * 1000;

    /** Size of the RFCorder header that {@code /dat} strips from the start of every wav part. */
    static final int DAT_HEADER_BYTES = 216;

    @Inject
    MetadataCache cache;

    @Inject
    DownloadStatsRepository stats;

    /**
     * Records a download once its body was streamed — unless the client went away meanwhile.
     * Writing to a connection the client already closed does not reliably fail (the output stream
     * silently drops the data), so "the stream finished without exception" alone would also count
     * aborted downloads.
     */
    void recordDelivered(HttpServerResponse response, int id, String format, int part, long bytes) {
        if (response.closed()) {
            return;
        }
        stats.record(id, format, part, bytes);
    }

    /** Descriptor for the id or 404 (instead of an NPE turning into a 500). */
    RecordingDescriptor requireDescriptor(int id) {
        var descriptor = cache.getDescriptor(id);
        if (descriptor == null) {
            throw new NotFoundException("Unknown recording: " + id);
        }
        return descriptor;
    }

    /** Part descriptor for the index or 404. */
    static RecordingPartDescriptor requirePart(RecordingDescriptor descriptor, int part) {
        if (part < 0 || part >= descriptor.parts().size()) {
            throw new NotFoundException("Unknown part %d of recording %d".formatted(part, descriptor.id()));
        }
        return descriptor.parts().get(part);
    }

    /** Part file that exists on disk, or 404. */
    static File requireFile(RecordingDescriptor descriptor, String name) {
        var file = partFile(descriptor, name);
        if (!file.isFile()) {
            throw new NotFoundException("Missing part file: " + name);
        }
        return file;
    }

    /** All part files of the recording, each verified to exist on disk. */
    static void requireAllParts(RecordingDescriptor descriptor) {
        descriptor.parts().forEach(part -> requireFile(descriptor, part.name()));
    }

    static File partFile(RecordingDescriptor descriptor, String name) {
        return new File(new File(descriptor.basePath()), name);
    }

    static long totalBytes(RecordingDescriptor descriptor) {
        return descriptor.parts().stream().mapToLong(RecordingPartDescriptor::size).sum();
    }

    /** Newest mtime across all part files of the recording. */
    static Date lastModified(RecordingDescriptor descriptor) {
        return new Date(descriptor.parts().stream()
                .mapToLong(part -> partFile(descriptor, part.name()).lastModified())
                .max().orElse(0L));
    }

    static String attachment(String filename) {
        return String.format("attachment; filename=\"%s\"", filename);
    }

    /** 200 for a full response, 206 with Content-Range for a partial one. */
    static Response.ResponseBuilder partial(StreamingOutput stream, ByteRange range) {
        return range == null
                ? Response.ok(stream)
                : Response.status(Response.Status.PARTIAL_CONTENT).entity(stream)
                        .header("Content-Range", range.contentRange());
    }

    /** Common download headers: exact length, resumability, mtime and filename. */
    static Response.ResponseBuilder fileHeaders(Response.ResponseBuilder builder, long contentLength,
                                                long lastModifiedMillis, String disposition) {
        return builder
                .header(HttpHeaders.CONTENT_LENGTH, contentLength)
                .header("Accept-Ranges", "bytes")
                .lastModified(new Date(lastModifiedMillis))
                .header("Content-Disposition", disposition);
    }
}
