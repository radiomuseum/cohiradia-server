package org.radiomuseum.cohiradia.server.view;

import io.quarkus.qute.CheckedTemplate;
import io.quarkus.qute.TemplateInstance;
import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import org.radiomuseum.cohiradia.server.i18n.RequestLanguage;

@Path("/view/stats")
public class StatsViewResource {

    @Inject
    RequestLanguage language;

    @CheckedTemplate
    public static class Templates {
        public static native TemplateInstance stats();
    }

    @GET
    @Produces(MediaType.TEXT_HTML)
    public String getStats() {
        return language.render(Templates.stats());
    }
}
