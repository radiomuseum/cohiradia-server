package org.radiomuseum.cohiradia.server.resources.admin;

import io.quarkus.logging.Log;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.PATCH;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.apache.commons.io.FileUtils;
import org.eclipse.microprofile.context.ManagedExecutor;
import org.radiomuseum.cohiradia.meta.sdruno.SdrUnoHeaders;
import org.radiomuseum.cohiradia.meta.wav.HeaderUtils;
import org.radiomuseum.cohiradia.meta.yaml.YamlRepository;
import org.radiomuseum.cohiradia.server.ApplicationConfiguration;
import org.radiomuseum.cohiradia.server.repositories.GitRepository;
import org.radiomuseum.cohiradia.server.repositories.MetadataCache;
import org.radiomuseum.cohiradia.server.services.ChecksumIndexService;
import org.radiomuseum.cohiradia.server.transformer.TransformerFacade;

import java.io.File;
import java.io.IOException;
import java.util.Arrays;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Operational endpoints, separated from the public read-only APIs and guarded by
 * {@link AdminTokenFilter} (header {@code X-Admin-Token}, config {@code rmorg.admin.token}):
 * metadata git pull, cache reload, recording imports, checksum indexing and wav header patching.
 */
@Path("/api/admin")
@AdminAccess
@ApplicationScoped
@Produces(MediaType.APPLICATION_JSON)
public class AdminResource {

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

    private final AtomicBoolean importRunning = new AtomicBoolean(false);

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

    /** Async transform of all recordings; single-flight so repeated calls cannot stack full imports. */
    @POST
    @Path("/import")
    public Response importRecordings() {
        if (!importRunning.compareAndSet(false, true)) {
            return Response.status(Response.Status.CONFLICT).entity("{\"status\":\"already running\"}").build();
        }
        executor.submit(() -> {
            try {
                var repository = new YamlRepository();
                Arrays.stream(Objects.requireNonNull(config.basePathMetadata().listFiles()))
                        .filter(YamlRepository::isYaml)
                        .map(repository::read)
                        .forEach(transformer::transform);
                Log.infof("Import finished.");
                cache.init();
                Log.infof("Cache reload finished.");
            } finally {
                importRunning.set(false);
            }
        });
        return Response.accepted().entity("{\"status\":\"started\"}").build();
    }

    @POST
    @Path("/import/{id}")
    public Response reImportRecording(@PathParam("id") int id) {
        var metaData = cache.get(id);
        if (metaData.isEmpty()) {
            return Response.status(Response.Status.NOT_FOUND).build();
        }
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
        return Response.ok().build();
    }

    /** Starts the asynchronous checksum indexing run that unlocks resumable zip downloads. */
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

    /**
     * Clears the auxi next-filename reference of one wav file in storage (surgical in-place patch
     * of the 96-byte field, no full header rewrite) and returns the resulting header.
     */
    @PATCH
    @Path("/wav/nfn/{name}")
    @Produces(MediaType.TEXT_PLAIN)
    public String patchNextFilename(@PathParam("name") String name) throws IOException {
        var file = new File(config.basePathStorage(), name);
        if (!file.isFile()) {
            throw new jakarta.ws.rs.NotFoundException("Unknown wav file: " + name);
        }
        HeaderUtils.clearNextFilename(file);
        return SdrUnoHeaders.create(file).toString();
    }
}
