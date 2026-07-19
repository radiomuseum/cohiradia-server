package org.radiomuseum.cohiradia.server.resources.metadata;

import io.quarkus.logging.Log;
import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.apache.commons.io.FileUtils;
import org.eclipse.microprofile.context.ManagedExecutor;
import org.radiomuseum.cohiradia.meta.yaml.MetaData;
import org.radiomuseum.cohiradia.meta.yaml.YamlRepository;
import org.radiomuseum.cohiradia.server.ApplicationConfiguration;
import org.radiomuseum.cohiradia.server.repositories.GitRepository;
import org.radiomuseum.cohiradia.server.repositories.MetadataCache;
import org.radiomuseum.cohiradia.server.services.ChecksumIndexService;
import org.radiomuseum.cohiradia.server.transformer.TransformerFacade;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Objects;

@Path("/api/metadata")
@Produces(MediaType.APPLICATION_JSON)
public class MetaDataResource {

    @Inject
    MetadataCache cache;

    @Inject
    GitRepository gitRepository;

    @Inject
    ApplicationConfiguration config;

    @Inject
    ManagedExecutor executor;

    @Inject
    TransformerFacade transformer;

    @Inject
    ChecksumIndexService checksumIndex;

    @GET
    public Response getMetaDataList() {
        var result = cache.getAll().map(this::convert).toList();
        return Response.ok(result).build();
    }

    @POST
    @Path("/pull")
    public Response pullGitRepository() {
        return gitRepository.pull() ? Response.ok().build() : Response.serverError().build();
    }

    @POST
    @Path("/reload")
    public Response reloadCache() {
        cache.reload();
        return Response.ok().build();
    }

    @POST
    @Path("/import")
    public Response importRecordings() {

        executor.submit(() -> {
            var repository = new YamlRepository();
            Arrays.stream(Objects.requireNonNull(config.basePathMetadata().listFiles()))
                    .filter(YamlRepository::isYaml)
                    .map(repository::read)
                    .forEach(transformer::transform);
            Log.infof("Import finished.");
            cache.init();
            Log.infof("Cache reload finished.");
        });
        return Response.ok().build();
    }

    @POST
    @Path("/import/{id}")
    public Response reImportRecording(@PathParam("id") int id) {

        var metaData = cache.get(id);
        if (metaData.isEmpty()) {
            return Response.serverError().build();
        } else {
            File originalPath = new File(config.basePathStorage(), metaData.get().getUri());
            if (originalPath.exists()) {
                Log.infof("Original directory=[%s] exists.", originalPath.getAbsolutePath());
                var target = new File(config.basePathDescriptor(), Integer.toString(id));
                try {
                    Log.infof("Delete directory=[%s]", target.getAbsolutePath());
                    FileUtils.deleteDirectory(target);
                    executor.submit(() -> {
                        transformer.transform(metaData.get());
                        cache.init();
                    });
                } catch (IOException e) {
                    throw new RuntimeException(e);
                }
            }
        }
        return Response.ok().build();
    }

    /**
     * Starts the asynchronous checksum indexing run (CRC-32/SHA-256 per part, persisted into the
     * descriptor files) that unlocks resumable zip downloads. 202 when started, 409 when a run is
     * already in flight. Progress via {@code GET /index-checksums} and the server log.
     */
    @POST
    @Path("/index-checksums")
    public Response indexChecksums() {
        return checksumIndex.start()
                ? Response.accepted().entity("{\"status\":\"started\"}").build()
                : Response.status(Response.Status.CONFLICT).entity("{\"status\":\"already running\"}").build();
    }

    @GET
    @Path("/index-checksums")
    public Response indexChecksumsStatus() {
        return Response.ok("{\"running\":%s,\"lastResult\":\"%s\"}"
                .formatted(checksumIndex.isRunning(), checksumIndex.lastResult())).build();
    }

    @GET
    @Path("/{id}")
    public Response getData(@PathParam("id") int id) {

        return cache.get(id)
                .map(Response::ok)
                .orElse(Response.serverError())
                .build();
    }

    @GET
    @Produces(MediaType.APPLICATION_JSON)
    @Path("/info-descriptors")
    public Response getInfoDescriptors() {
        return Response.ok(cache.getAllDescriptors().count()).build();
    }

    @GET
    @Produces(MediaType.APPLICATION_JSON)
    @Path("/info-metadata")
    public Response getInfoMetadata() {
        return Response.ok(cache.getAll().count()).build();
    }

    @GET
    @Produces(MediaType.APPLICATION_JSON)
    @Path("/{id}/attachments")
    public Response getAttachment(@PathParam("id") int id) {
        var descriptor = cache.getDescriptor(id);
        if (descriptor == null) {
            return Response.status(Response.Status.NOT_FOUND).build();
        }

        var attachmentDir = new File(new File(descriptor.basePath()), "attachments");
        var result = new ArrayList<>();
        if (attachmentDir.exists()) {
            for (File file : Objects.requireNonNull(attachmentDir.listFiles())) {
                var parent = file.getParentFile().getParentFile().getName();
                result.add(AttachmentDto.builder()
                        .name(file.getName())
                        .url(String.format("https://cohiradia.radiomuseum.org/download/data/%s/attachments/%s", parent, file.getName()))
                        .build());
            }
        }

        return Response.ok(result).build();
    }

    private MetaDataSummaryDto convert(MetaData metadata) {
        return MetaDataSummaryDto.builder()
                .startTimestamp(metadata.getRecordingDate().toString())
                .content(metadata.getContent())
                .band(metadata.getBand())
                .country(metadata.getLocationCountry())
                .countryId(metadata.getLocationCountryFk())
                .type(metadata.getRecordingType())
                .id(metadata.getId())
                .city(metadata.getLocationCity()).build();
    }

}
