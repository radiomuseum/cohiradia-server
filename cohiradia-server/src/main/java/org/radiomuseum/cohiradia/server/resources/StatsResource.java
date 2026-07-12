package org.radiomuseum.cohiradia.server.resources;

import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import org.radiomuseum.cohiradia.server.repositories.DownloadStatsRepository;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

@Path("/api/stats")
@Produces(MediaType.APPLICATION_JSON)
public class StatsResource {

    @Inject
    DownloadStatsRepository stats;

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
     * Total completed downloads per recording (all formats and parts summed), most downloaded first.
     */
    @GET
    @Path("/downloads/totals")
    public List<DownloadTotalDto> totals() {
        Map<Integer, Long> totals = stats.getCounts().stream()
                .collect(Collectors.groupingBy(
                        DownloadStatsRepository.DownloadCount::id,
                        TreeMap::new,
                        Collectors.summingLong(DownloadStatsRepository.DownloadCount::count)));

        return totals.entrySet().stream()
                .map(e -> DownloadTotalDto.builder().id(e.getKey()).total(e.getValue()).build())
                .sorted(Comparator.<DownloadTotalDto>comparingLong(DownloadTotalDto::total).reversed()
                        .thenComparingInt(DownloadTotalDto::id))
                .toList();
    }
}
