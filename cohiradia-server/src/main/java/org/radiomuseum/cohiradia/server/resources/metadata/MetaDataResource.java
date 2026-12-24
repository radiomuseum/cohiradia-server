package org.radiomuseum.cohiradia.server.resources.metadata;

import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.radiomuseum.cohiradia.meta.yaml.MetaData;
import org.radiomuseum.cohiradia.server.ApplicationConfiguration;
import org.radiomuseum.cohiradia.server.repositories.MetadataCache;
import org.radiomuseum.cohiradia.server.resources.files.AttachmentResource;

/**
 * Public read-only metadata API. The operational endpoints (git pull, cache reload, imports,
 * checksum indexing, wav header patching) live in the token-guarded {@code /api/admin} resource.
 */
@Path("/api/metadata")
@Produces(MediaType.APPLICATION_JSON)
public class MetaDataResource {

    @Inject
    MetadataCache cache;

    @Inject
    ApplicationConfiguration config;

    @GET
    public Response getMetaDataList() {
        var result = cache.getAll().map(this::convert).toList();
        return Response.ok(result).build();
    }

    @GET
    @Path("/{id}")
    public Response getData(@PathParam("id") int id) {

        return cache.get(id)
                .map(Response::ok)
                .orElse(Response.status(Response.Status.NOT_FOUND))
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

    /** Names and links only; the files need a sign-in. */
    @GET
    @Produces(MediaType.APPLICATION_JSON)
    @Path("/{id}/attachments")
    public Response getAttachment(@PathParam("id") int id) {
        var descriptor = cache.getDescriptor(id);
        if (descriptor == null) {
            return Response.status(Response.Status.NOT_FOUND).build();
        }

        var baseUrl = config.publicBaseUrl().replaceAll("/+$", "");
        var result = AttachmentResource.list(descriptor).stream()
                .map(file -> AttachmentDto.builder()
                        .name(file.getName())
                        .url(baseUrl + AttachmentResource.path(id, file.getName()))
                        .build())
                .toList();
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
