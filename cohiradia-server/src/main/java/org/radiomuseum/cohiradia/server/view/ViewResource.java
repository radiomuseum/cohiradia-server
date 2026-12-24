package org.radiomuseum.cohiradia.server.view;

import io.quarkus.qute.CheckedTemplate;
import io.quarkus.qute.TemplateInstance;
import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import org.radiomuseum.cohiradia.meta.dat.DatFilename;
import org.radiomuseum.cohiradia.meta.descriptor.RecordingDescriptor;
import org.radiomuseum.cohiradia.meta.yaml.MetaData;
import org.radiomuseum.cohiradia.server.i18n.RequestLanguage;
import org.radiomuseum.cohiradia.server.repositories.MetadataCache;
import org.radiomuseum.cohiradia.server.resources.files.AttachmentResource;

import java.math.BigDecimal;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

@Path("/view/recordings")
public class ViewResource {

    /**
     * A recording as shown in the views: the descriptor plus what the curated metadata knows about
     * it. Recordings without metadata fall back to the descriptor's name and start date.
     */
    public record RecordingView(RecordingDescriptor descriptor, String title, ZonedDateTime recorded) {

        private static final DateTimeFormatter FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm z");
        private static final DateTimeFormatter SHORT_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

        public String recordedFormatted() {
            return recorded == null ? "" : recorded.format(FORMAT);
        }

        /** Without the offset, which only the detail page has room for. */
        public String recordedShort() {
            return recorded == null ? "" : recorded.format(SHORT_FORMAT);
        }

        /** 1250000 becomes 1250, 62500 becomes 62.5. */
        public String sampleRateKsps() {
            return BigDecimal.valueOf(descriptor.sampleRate(), 3).stripTrailingZeros().toPlainString();
        }

        /** The descriptor holds Hz. */
        public int centerFrequencyKhz() {
            return descriptor.centerFrequency() / 1000;
        }
    }

    /** An additional file of a recording, usually far smaller than the recording itself. */
    public record AttachmentView(String name, String link, long bytes) {

        public String size() {
            double megabytes = bytes / (1024.0 * 1024);
            return megabytes >= 1 ? String.format(Locale.ROOT, "%.1f MB", megabytes)
                    : Math.max(1, Math.round(bytes / 1024.0)) + " KB";
        }
    }

    @Inject
    MetadataCache cache;

    @Inject
    RequestLanguage language;

    @CheckedTemplate(requireTypeSafeExpressions = false)
    public static class Templates {
        public static native TemplateInstance recording(RecordingView recording, String waveName,
                                                        List<AttachmentView> attachments);
        public static native TemplateInstance recordings(List<RecordingView> recordings);
    }

    @GET
    @Path("/{id}")
    @Produces(MediaType.TEXT_HTML)
    public String getRecording(@PathParam("id") int id) {
        var descriptor = cache.getDescriptor(id);
        if (descriptor == null) {
            throw new NotFoundException("Unknown recording: " + id);
        }
        var attachments = AttachmentResource.list(descriptor).stream()
                .map(file -> new AttachmentView(file.getName(), AttachmentResource.path(id, file.getName()), file.length()))
                .toList();
        return language.render(Templates.recording(view(descriptor),
                DatFilename.generate(descriptor).replace(".dat", ""), attachments));
    }

    /** All recordings, newest first. */
    @GET
    @Path("/")
    @Produces(MediaType.TEXT_HTML)
    public String getRecordings() {
        var recordings = cache.getAllDescriptors().map(this::view)
                .sorted(Comparator.comparing(RecordingView::recorded, Comparator.nullsFirst(Comparator.naturalOrder())).reversed())
                .toList();
        return language.render(Templates.recordings(recordings));
    }

    private RecordingView view(RecordingDescriptor descriptor) {
        var metadata = cache.get(descriptor.id());
        return new RecordingView(descriptor,
                metadata.map(MetaData::getContent).orElse(descriptor.name()),
                metadata.map(MetaData::getRecordingDate).orElse(descriptor.startDate()));
    }
}
