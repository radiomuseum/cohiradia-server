package org.radiomuseum.cohiradia.server.resources;

import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.HEAD;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.StreamingOutput;
import org.apache.commons.io.IOUtils;
import org.radiomuseum.cohiradia.meta.dat.DatFilename;
import org.radiomuseum.cohiradia.meta.descriptor.RecordingDescriptor;
import org.radiomuseum.cohiradia.meta.descriptor.RecordingPartDescriptor;
import org.radiomuseum.cohiradia.meta.zip.VirtualZip;
import org.radiomuseum.cohiradia.server.ApplicationConfiguration;
import org.radiomuseum.cohiradia.server.repositories.DownloadStatsRepository;
import org.radiomuseum.cohiradia.server.repositories.MetadataCache;

import java.io.BufferedInputStream;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.util.Date;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

@Path("/files")
public class FileResource {

    private static final int BUFFER_SIZE = 8192 * 1000;

    /** Size of the RFCorder header that {@code /dat} strips from the start of every wav part. */
    private static final int DAT_HEADER_BYTES = 216;

    @Inject
    MetadataCache cache;

    @Inject
    DownloadStatsRepository stats;

    @Inject
    ApplicationConfiguration config;

    /** Streams one wav part; supports resumable downloads via Range/If-Range (206). */
    @GET
    @Path("/wav/{id}")
    @Produces(MediaType.APPLICATION_OCTET_STREAM)
    public Response getWav(@PathParam("id") int id, @QueryParam("part") int part,
                           @HeaderParam("Range") String range, @HeaderParam("If-Range") String ifRange) {
        var descriptor = requireDescriptor(id);
        var recordingPart = requirePart(descriptor, part);
        var file = requireFile(descriptor, recordingPart.name());
        long total = file.length();
        var byteRange = ByteRange.resolve(range, ifRange, total, file.lastModified());
        long first = byteRange == null ? 0 : byteRange.start();
        long count = byteRange == null ? total : byteRange.length();
        boolean complete = byteRange == null || byteRange.coversEverything();

        StreamingOutput stream = output -> {
            try (var src = new BufferedInputStream(
                    Files.newInputStream(file.toPath(), StandardOpenOption.READ), BUFFER_SIZE)) {
                IOUtils.copyLarge(src, output, first, count);
            }
            // Only reached when everything requested was streamed without error. Partial (range)
            // responses are not counted as downloads.
            if (complete) {
                stats.record(id, "wav", part, recordingPart.size());
            }
        };

        return fileHeaders(partial(stream, byteRange), count, file.lastModified(), attachment(recordingPart.name()))
                .build();
    }

    /** Same headers as {@link #getWav} — exact size and mtime of the part file — without the body. */
    @HEAD
    @Path("/wav/{id}")
    @Produces(MediaType.APPLICATION_OCTET_STREAM)
    public Response headWav(@PathParam("id") int id, @QueryParam("part") int part) {
        var descriptor = requireDescriptor(id);
        var recordingPart = requirePart(descriptor, part);
        var file = requireFile(descriptor, recordingPart.name());
        return fileHeaders(Response.ok(), file.length(), file.lastModified(), attachment(recordingPart.name()))
                .type(MediaType.APPLICATION_OCTET_STREAM)
                .build();
    }

    @GET
    @Path("/wavzip/{id}")
    @Produces("application/zip")
    public Response getWavZip(@PathParam("id") int id) {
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
            stats.record(id, "zip", -1, totalBytes(descriptor));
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
    @Path("/wavzip/{id}")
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
     * Streams all parts as one dat file (per-part header stripped); supports resumable downloads
     * via Range/If-Range (206) — the range addresses the concatenated logical stream.
     */
    @GET
    @Path("/dat/{id}")
    @Produces(MediaType.APPLICATION_OCTET_STREAM)
    public Response getDat(@PathParam("id") int id,
                           @HeaderParam("Range") String range, @HeaderParam("If-Range") String ifRange) {
        var descriptor = requireDescriptor(id);
        requireAllParts(descriptor);
        long total = datContentLength(descriptor);
        long lastModifiedMillis = lastModified(descriptor).getTime();
        var byteRange = ByteRange.resolve(range, ifRange, total, lastModifiedMillis);
        long first = byteRange == null ? 0 : byteRange.start();
        long count = byteRange == null ? total : byteRange.length();
        boolean complete = byteRange == null || byteRange.coversEverything();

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
            // Only reached when everything requested was streamed without error. Partial (range)
            // responses are not counted as downloads.
            if (complete) {
                stats.record(id, "dat", -1, totalBytes(descriptor));
            }
        };

        return fileHeaders(partial(stream, byteRange), count, lastModifiedMillis, attachment(DatFilename.generate(descriptor)))
                .build();
    }

    /** Same headers as {@link #getDat} — exact concatenated size after header stripping — without the body. */
    @HEAD
    @Path("/dat/{id}")
    @Produces(MediaType.APPLICATION_OCTET_STREAM)
    public Response headDat(@PathParam("id") int id) {
        var descriptor = requireDescriptor(id);
        requireAllParts(descriptor);
        return fileHeaders(Response.ok(), datContentLength(descriptor), lastModified(descriptor).getTime(),
                attachment(DatFilename.generate(descriptor)))
                .type(MediaType.APPLICATION_OCTET_STREAM)
                .build();
    }

    /** 200 for a full response, 206 with Content-Range for a partial one. */
    private static Response.ResponseBuilder partial(StreamingOutput stream, ByteRange range) {
        return range == null
                ? Response.ok(stream)
                : Response.status(Response.Status.PARTIAL_CONTENT).entity(stream)
                        .header("Content-Range", range.contentRange());
    }

    /** Common download headers: exact length, resumability, mtime and filename. */
    private static Response.ResponseBuilder fileHeaders(Response.ResponseBuilder builder, long contentLength,
                                                        long lastModifiedMillis, String disposition) {
        return builder
                .header(HttpHeaders.CONTENT_LENGTH, contentLength)
                .header("Accept-Ranges", "bytes")
                .lastModified(new Date(lastModifiedMillis))
                .header("Content-Disposition", disposition);
    }

    /**
     * Resumable zip download of the whole recording as deterministic virtual store-only ZIP
     * (first entry: generated SHA256SUMS.txt). Unlike the legacy {@code /wavzip} stream, the
     * archive layout is precomputed from the indexed part checksums, so Content-Length is exact
     * and any byte range can be served (Range/If-Range with a strong ETag). Only available once
     * all parts carry checksums ({@code POST /api/metadata/index-checksums}), 404 otherwise.
     */
    @GET
    @Path("/zip/{id}")
    @Produces("application/zip")
    public Response getZip(@PathParam("id") int id,
                           @HeaderParam("Range") String range, @HeaderParam("If-Range") String ifRange) {
        var zip = requireVirtualZip(id);
        long total = zip.totalSize();
        var byteRange = ByteRange.resolve(range, ifRange, total, zip.lastModifiedEpochMs(), zip.etag());
        long first = byteRange == null ? 0 : byteRange.start();
        long last = byteRange == null ? total - 1 : byteRange.end();
        boolean complete = byteRange == null || byteRange.coversEverything();

        StreamingOutput stream = output -> {
            zip.write(first, last, output);
            // Only reached when everything requested was streamed without error (a stale source
            // aborts the stream, see VirtualZip). Partial responses are not counted as downloads.
            if (complete) {
                stats.record(id, "zip", -1, total);
            }
        };

        return zipHeaders(partial(stream, byteRange), zip, last - first + 1).build();
    }

    /** Same headers as {@link #getZip} without the body; cheap — the layout lives in memory. */
    @HEAD
    @Path("/zip/{id}")
    @Produces("application/zip")
    public Response headZip(@PathParam("id") int id) {
        var zip = requireVirtualZip(id);
        return zipHeaders(Response.ok(), zip, zip.totalSize()).build();
    }

    /**
     * Metalink 4 document (RFC 5854) listing every wav part of the recording as an individual
     * download — for download managers (aria2, DownThemAll, ...), which then fetch the parts via
     * the resumable {@code /files/wav} endpoint, verify them against the SHA-256 hashes (present
     * once the recording is indexed) and can retry/resume each file independently.
     */
    @GET
    @Path("/metalink/{id}")
    @Produces("application/metalink4+xml")
    public Response getMetalink(@PathParam("id") int id) {
        var descriptor = requireDescriptor(id);
        requireAllParts(descriptor);

        var parts = descriptor.parts();
        var files = IntStream.range(0, parts.size())
                .mapToObj(i -> metalinkFile(descriptor, parts.get(i),
                        "%s/files/wav/%d?part=%d".formatted(config.publicBaseUrl(), id, i)))
                .collect(Collectors.joining("\n"))
                .indent(2);
        var xml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <metalink xmlns="urn:ietf:params:xml:ns:metalink">
                  <generator>cohiradia-server</generator>
                %s</metalink>
                """.formatted(files);

        return Response.ok(xml)
                .header("Content-Disposition", attachment(descriptor.name().toLowerCase() + ".meta4"))
                .build();
    }

    /** One RFC 5854 file entry; the hash line is only present once the part is indexed. */
    private String metalinkFile(RecordingDescriptor descriptor, RecordingPartDescriptor part, String url) {
        var hash = part.sha256() == null || part.sha256().isBlank()
                ? ""
                : "\n  <hash type=\"sha-256\">%s</hash>".formatted(part.sha256());
        return """
                <file name="%s">
                  <size>%d</size>%s
                  <url priority="1">%s</url>
                </file>""".formatted(
                escapeXml(part.name()), partFile(descriptor, part.name()).length(), hash, escapeXml(url));
    }

    private static String escapeXml(String value) {
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&apos;");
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

    /** Descriptor for the id or 404 (instead of an NPE turning into a 500). */
    private RecordingDescriptor requireDescriptor(int id) {
        var descriptor = cache.getDescriptor(id);
        if (descriptor == null) {
            throw new NotFoundException("Unknown recording: " + id);
        }
        return descriptor;
    }

    /** Part descriptor for the index or 404. */
    private static RecordingPartDescriptor requirePart(RecordingDescriptor descriptor, int part) {
        if (part < 0 || part >= descriptor.parts().size()) {
            throw new NotFoundException("Unknown part %d of recording %d".formatted(part, descriptor.id()));
        }
        return descriptor.parts().get(part);
    }

    /** Part file that exists on disk, or 404. */
    private static File requireFile(RecordingDescriptor descriptor, String name) {
        var file = partFile(descriptor, name);
        if (!file.isFile()) {
            throw new NotFoundException("Missing part file: " + name);
        }
        return file;
    }

    /** All part files of the recording, each verified to exist on disk. */
    private static void requireAllParts(RecordingDescriptor descriptor) {
        descriptor.parts().forEach(part -> requireFile(descriptor, part.name()));
    }

    /** Exact number of bytes {@code /dat} delivers: all part files minus the stripped headers. */
    private static long datContentLength(RecordingDescriptor descriptor) {
        return descriptor.parts().stream()
                .mapToLong(part -> requireFile(descriptor, part.name()).length() - DAT_HEADER_BYTES)
                .sum();
    }

    /** Newest mtime across all part files of the recording. */
    private static Date lastModified(RecordingDescriptor descriptor) {
        return new Date(descriptor.parts().stream()
                .mapToLong(part -> partFile(descriptor, part.name()).lastModified())
                .max().orElse(0L));
    }

    private static File partFile(RecordingDescriptor descriptor, String name) {
        return new File(new File(descriptor.basePath()), name);
    }

    private static long totalBytes(RecordingDescriptor descriptor) {
        return descriptor.parts().stream().mapToLong(RecordingPartDescriptor::size).sum();
    }

    private static String attachment(String filename) {
        return String.format("attachment; filename=\"%s\"", filename);
    }
}