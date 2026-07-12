package org.radiomuseum.cohiradia.server.resources;

import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import org.radiomuseum.cohiradia.meta.yaml.MetaData;
import org.radiomuseum.cohiradia.server.repositories.DownloadStatsRepository;
import org.radiomuseum.cohiradia.server.repositories.MetadataCache;

import java.util.Comparator;
import java.util.List;

@Path("/api/stats")
@Produces(MediaType.APPLICATION_JSON)
public class StatsResource {

    @Inject
    DownloadStatsRepository stats;

    @Inject
    MetadataCache cache;

    /** High-level summary: total downloads, distinct recordings, delivered volume, time range. */
    @GET
    @Path("/overview")
    public OverviewDto overview() {
        var o = stats.getOverview();
        return OverviewDto.builder()
                .totalDownloads(o.totalDownloads())
                .distinctRecordings(o.distinctRecordings())
                .totalBytes(o.totalBytes())
                .firstEvent(o.firstEvent() == null ? null : o.firstEvent().toString())
                .lastEvent(o.lastEvent() == null ? null : o.lastEvent().toString())
                .build();
    }

    /**
     * Full breakdown: one row per (recording, format, part), so single wav parts stay
     * distinguishable from whole-recording zip/dat downloads.
     */
    @GET
    @Path("/downloads")
    public List<DownloadCountDto> downloads() {
        return stats.getCounts().stream()
                .map(c -> DownloadCountDto.builder()
                        .id(c.id()).format(c.format()).part(c.part()).count(c.count())
                        .build())
                .sorted(Comparator.<DownloadCountDto>comparingInt(DownloadCountDto::id)
                        .thenComparing((DownloadCountDto d) -> d.format())
                        .thenComparingInt(DownloadCountDto::part))
                .toList();
    }

    /**
     * Total completed downloads per recording (all formats and parts summed), most downloaded first,
     * enriched with the recording title.
     */
    @GET
    @Path("/downloads/totals")
    public List<DownloadTotalDto> totals() {
        return stats.getTotalsByRecording().stream()
                .map(t -> DownloadTotalDto.builder().id(t.id()).name(nameOf(t.id())).total(t.total()).build())
                .sorted(Comparator.<DownloadTotalDto>comparingLong(DownloadTotalDto::total).reversed()
                        .thenComparingInt(DownloadTotalDto::id))
                .toList();
    }

    /** Downloads per calendar month, chronologically ordered. Optional {@code id} filters to one recording. */
    @GET
    @Path("/downloads/monthly")
    public List<MonthlyCountDto> monthly(@QueryParam("id") Integer id) {
        return stats.getMonthly(id).stream()
                .map(m -> MonthlyCountDto.builder().month(m.month()).count(m.count()).build())
                .toList();
    }

    private String nameOf(int id) {
        return cache.get(id)
                .map(MetaData::getContent)
                .filter(s -> s != null && !s.isBlank())
                .orElseGet(() -> {
                    var descriptor = cache.getDescriptor(id);
                    return descriptor != null ? descriptor.name() : "#" + id;
                });
    }
}
