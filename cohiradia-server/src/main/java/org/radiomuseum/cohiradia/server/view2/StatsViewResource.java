package org.radiomuseum.cohiradia.server.view2;

import io.quarkus.qute.CheckedTemplate;
import io.quarkus.qute.TemplateInstance;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;

@Path("/view2/stats")
public class StatsViewResource {

    @CheckedTemplate
    public static class Templates {
        public static native TemplateInstance stats();
    }

    @GET
    @Produces(MediaType.TEXT_HTML)
    public TemplateInstance getStats() {
        return Templates.stats();
    }
}
