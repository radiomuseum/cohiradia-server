package org.radiomuseum.cohiradia.server.resources.files;

import jakarta.ws.rs.GET;
import jakarta.ws.rs.HEAD;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.StreamingOutput;
import org.apache.commons.io.IOUtils;
import org.radiomuseum.cohiradia.meta.descriptor.RecordingDescriptor;

import java.io.BufferedInputStream;
import java.io.File;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/**
 * Additional files of a recording, e.g. a short audio clip or a PDF, from the directory
 * {@code attachments} next to its parts. The public metadata API lists them, the files themselves
 * need a sign-in like the recordings. Resumable, not counted in the download statistics.
 */
@Path("/files/attachment/{id}/{name}")
@Produces(MediaType.APPLICATION_OCTET_STREAM)
public class AttachmentResource extends BaseFileResource {

    /** The attachments of a recording by name, without unreadable and hidden files such as .DS_Store. */
    public static List<File> list(RecordingDescriptor descriptor) {
        var files = new File(descriptor.basePath(), "attachments").listFiles(
                file -> file.isFile() && file.canRead() && !file.isHidden());
        return files == null ? List.of() : Arrays.stream(files).sorted(Comparator.comparing(File::getName)).toList();
    }

    /** Path of an attachment on this server. */
    public static String path(int id, String name) {
        return "/files/attachment/%d/%s".formatted(id, encode(name));
    }

    @GET
    public Response get(@PathParam("id") int id, @PathParam("name") String name,
                        @HeaderParam("Range") String range, @HeaderParam("If-Range") String ifRange) {
        var file = requireAttachment(id, name);
        long total = file.length();
        var byteRange = ByteRange.resolve(range, ifRange, total, file.lastModified());
        long first = byteRange == null ? 0 : byteRange.start();
        long count = byteRange == null ? total : byteRange.length();
        StreamingOutput stream = output -> {
            try (var source = new BufferedInputStream(Files.newInputStream(file.toPath()))) {
                IOUtils.copyLarge(source, output, first, count);
            }
        };
        return fileHeaders(partial(stream, byteRange), count, file.lastModified(), disposition(file.getName())).build();
    }

    @HEAD
    public Response head(@PathParam("id") int id, @PathParam("name") String name) {
        var file = requireAttachment(id, name);
        return fileHeaders(Response.ok(), file.length(), file.lastModified(), disposition(file.getName()))
                .type(MediaType.APPLICATION_OCTET_STREAM).build();
    }

    /** Compares with the existing names instead of building a path, so a name cannot leave the directory. */
    private File requireAttachment(int id, String name) {
        return list(requireDescriptor(id)).stream().filter(file -> file.getName().equals(name)).findFirst()
                .orElseThrow(() -> new NotFoundException("Unknown attachment of recording " + id));
    }

    /** Names are chosen by people and may contain spaces, umlauts or quotes (RFC 6266). */
    private static String disposition(String name) {
        return "%s; filename*=UTF-8''%s".formatted(attachment(name.replaceAll("[^ -~]|[\"\\\\]", "_")), encode(name));
    }

    private static String encode(String text) {
        return URLEncoder.encode(text, StandardCharsets.UTF_8).replace("+", "%20").replace("*", "%2A");
    }
}
