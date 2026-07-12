package org.radiomuseum.cohiradia.server.resources;

import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.StreamingOutput;
import org.apache.commons.io.IOUtils;
import org.radiomuseum.cohiradia.meta.dat.DatFilename;
import org.radiomuseum.cohiradia.meta.descriptor.RecordingDescriptor;
import org.radiomuseum.cohiradia.meta.descriptor.RecordingPartDescriptor;
import org.radiomuseum.cohiradia.server.repositories.DownloadStatsRepository;
import org.radiomuseum.cohiradia.server.repositories.MetadataCache;

import java.io.BufferedInputStream;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

@Path("/files")
public class FileResource {

    private static final int BUFFER_SIZE = 8192 * 1000;

    @Inject
    MetadataCache cache;

    @Inject
    DownloadStatsRepository stats;

    @GET
    @Path("/wav/{id}")
    @Produces(MediaType.APPLICATION_OCTET_STREAM)
    public Response getWav(@PathParam("id") int id, @QueryParam("part") int part) {
        var descriptor = cache.getDescriptor(id);
        var recordingPart = descriptor.parts().get(part);
        var file = new File(new File(descriptor.basePath()), recordingPart.name());

        StreamingOutput stream = output -> {
            try (var src = new BufferedInputStream(
                    Files.newInputStream(file.toPath(), StandardOpenOption.READ), BUFFER_SIZE)) {
                IOUtils.copy(src, output);
            }
            // Only reached when the full part was streamed without error.
            stats.record(id, "wav", part, recordingPart.size());
        };

        return Response.ok(stream)
                .header("Content-Disposition", attachment(recordingPart.name()))
                .build();
    }

    @GET
    @Path("/wavzip/{id}")
    @Produces("application/zip")
    public Response getWavZip(@PathParam("id") int id) {
        var descriptor = cache.getDescriptor(id);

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
                .header("Content-Disposition", attachment(descriptor.name().toLowerCase() + ".zip"))
                .build();
    }

    @GET
    @Path("/dat/{id}")
    @Produces(MediaType.APPLICATION_OCTET_STREAM)
    public Response getDat(@PathParam("id") int id) {
        var descriptor = cache.getDescriptor(id);

        StreamingOutput stream = output -> {
            for (var part : descriptor.parts()) {
                try (var src = new BufferedInputStream(
                        Files.newInputStream(partFile(descriptor, part.name()).toPath(), StandardOpenOption.READ), BUFFER_SIZE)) {
                    // Skip Header
                    src.skipNBytes(216);
                    IOUtils.copy(src, output);
                }
            }
            // Only reached when all parts were streamed without error.
            stats.record(id, "dat", -1, totalBytes(descriptor));
        };

        return Response.ok(stream)
                .header("Content-Disposition", attachment(DatFilename.generate(descriptor)))
                .build();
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