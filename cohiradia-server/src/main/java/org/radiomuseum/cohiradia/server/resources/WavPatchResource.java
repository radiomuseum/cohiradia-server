package org.radiomuseum.cohiradia.server.resources;

import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import org.radiomuseum.cohiradia.meta.sdruno.SdrUnoHeaders;
import org.radiomuseum.cohiradia.meta.wav.HeaderUtils;
import org.radiomuseum.cohiradia.server.ApplicationConfiguration;

import java.io.File;
import java.io.IOException;

@Path("/patch/wav/nfn")
public class WavPatchResource {

    @Inject
    ApplicationConfiguration config;

    @GET
    @Path("/{name}")
    @Produces(MediaType.TEXT_PLAIN)
    public String patchNextFilename(@PathParam("name") String name) throws IOException {
        var file = new File(config.basePathStorage(), name);
        var header = SdrUnoHeaders.create(file);
        header.auxi().nextfilename("");
        HeaderUtils.replaceHeader(header, file);
        header = SdrUnoHeaders.create(file);
        return header.toString();
    }
}