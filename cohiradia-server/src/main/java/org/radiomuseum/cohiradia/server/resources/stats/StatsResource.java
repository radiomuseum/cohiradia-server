package org.radiomuseum.cohiradia.server.resources.stats;

import jakarta.inject.Inject;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import org.radiomuseum.cohiradia.meta.yaml.MetaData;
import org.radiomuseum.cohiradia.server.repositories.DownloadStatsRepository;
import org.radiomuseum.cohiradia.server.repositories.DownloadStatsRepository.Granularity;
import org.radiomuseum.cohiradia.server.repositories.MetadataCache;

import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.time.format.DateTimeParseException;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

@Path("/api/stats")
@Produces(MediaType.APPLICATION_JSON)
public class StatsResource {

    @Inject
    DownloadStatsRepository stats;

    @Inject
    MetadataCache cache;

    /**
     * High-level summary: total downloads, distinct recordings, delivered volume, time range.
     * Optional {@code from}/{@code to} (inclusive {@code yyyy-MM-dd}, Europe/Zurich) limit the range.
     */
    @GET
    @Path("/overview")
    public OverviewDto overview(@QueryParam("from") String from, @QueryParam("to") String to) {
        var o = stats.getOverview(lowerBound(from), upperBound(to));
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
     * distinguishable from whole-recording zip/dat downloads. Optional {@code from}/{@code to}
     * (inclusive {@code yyyy-MM-dd}, Europe/Zurich) limit the range.
     */
    @GET
    @Path("/downloads")
    public List<DownloadCountDto> downloads(@QueryParam("from") String from, @QueryParam("to") String to) {
        return stats.getCounts(lowerBound(from), upperBound(to)).stream()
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
     * enriched with the recording title. Optional {@code from}/{@code to} (inclusive
     * {@code yyyy-MM-dd}, Europe/Zurich) limit the range.
     */
    @GET
    @Path("/downloads/totals")
    public List<DownloadTotalDto> totals(@QueryParam("from") String from, @QueryParam("to") String to) {
        return stats.getTotalsByRecording(lowerBound(from), upperBound(to)).stream()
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

    /**
     * Time series of download counts bucketed by {@code granularity} ({@code day}, {@code week} or
     * {@code month}, Europe/Zurich), chronologically ordered with empty buckets filled in. Optional
     * {@code from}/{@code to} (inclusive {@code yyyy-MM-dd}) limit the range; optional {@code id}
     * filters to one recording.
     */
    @GET
    @Path("/downloads/series")
    public List<SeriesPointDto> series(@QueryParam("granularity") @DefaultValue("month") String granularity,
                                       @QueryParam("from") String from,
                                       @QueryParam("to") String to,
                                       @QueryParam("id") Integer id) {
        Granularity g;
        try {
            g = Granularity.valueOf(granularity.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new BadRequestException("Unknown granularity: " + granularity);
        }
        return stats.getSeries(lowerBound(from), upperBound(to), id, g).stream()
                .map(b -> SeriesPointDto.builder().bucket(b.bucket()).count(b.count()).build())
                .toList();
    }

    /** Inclusive {@code yyyy-MM-dd} start date → start of that day in Europe/Zurich, or null. */
    private ZonedDateTime lowerBound(String date) {
        return date == null || date.isBlank() ? null
                : parseDate(date).atStartOfDay(DownloadStatsRepository.ZONE);
    }

    /** Inclusive {@code yyyy-MM-dd} end date → exclusive start of the following day, or null. */
    private ZonedDateTime upperBound(String date) {
        return date == null || date.isBlank() ? null
                : parseDate(date).plusDays(1).atStartOfDay(DownloadStatsRepository.ZONE);
    }

    private LocalDate parseDate(String date) {
        try {
            return LocalDate.parse(date);
        } catch (DateTimeParseException e) {
            throw new BadRequestException("Invalid date (expected yyyy-MM-dd): " + date);
        }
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
