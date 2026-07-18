package org.radiomuseum.cohiradia.server.repositories;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.quarkus.logging.Log;
import io.quarkus.runtime.Startup;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.radiomuseum.cohiradia.meta.utils.JacksonFactory;
import org.radiomuseum.cohiradia.server.ApplicationConfiguration;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.IsoFields;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Persists successful recording downloads to an append-only JSON-Lines log and keeps every event
 * (with its timestamp) in memory as the source of truth for aggregations. Only fully delivered
 * downloads are recorded — the caller invokes {@link #record} after the response body has been
 * streamed without error.
 */
@ApplicationScoped
public class DownloadStatsRepository {

    /**
     * All month/week/day bucketing uses this fixed zone so bucket borders stay stable regardless of
     * the offset stored with each event (events around midnight would otherwise drift between
     * buckets when the offset changes with daylight saving time).
     */
    public static final ZoneId ZONE = ZoneId.of("Europe/Zurich");

    @Inject
    ApplicationConfiguration config;

    private final ObjectMapper mapper = JacksonFactory.createJsonMapper();
    private final Queue<DownloadEvent> events = new ConcurrentLinkedQueue<>();
    private final Object writeLock = new Object();

    /** Aggregated count for a distinct (recording, format, part) combination. */
    public record DownloadCount(int id, String format, int part, long count) {
    }

    /** Total downloads for one recording across all formats and parts. */
    public record RecordingTotal(int id, long total) {
    }

    /** Downloads within one calendar month (ISO {@code yyyy-MM}). */
    public record MonthlyCount(String month, long count) {
    }

    /**
     * Downloads within one bucket of a time series. The bucket label depends on the granularity:
     * day {@code yyyy-MM-dd}, ISO week {@code yyyy-Www}, month {@code yyyy-MM}.
     */
    public record BucketCount(String bucket, long count) {
    }

    /** Bucket size for time-series aggregations. */
    public enum Granularity {
        DAY, WEEK, MONTH
    }

    /** High-level summary across all recorded downloads. */
    public record Overview(long totalDownloads, long distinctRecordings, long totalBytes,
                           ZonedDateTime firstEvent, ZonedDateTime lastEvent) {
    }

    @Startup
    public void init() {
        events.clear();
        var file = config.statsLog();
        if (file == null || !file.exists()) {
            Log.infof("No download-stats log yet at %s, starting empty.", file);
            return;
        }
        try {
            for (var line : Files.readAllLines(file.toPath(), StandardCharsets.UTF_8)) {
                if (line.isBlank()) {
                    continue;
                }
                try {
                    events.add(mapper.readValue(line, DownloadEvent.class));
                } catch (Exception e) {
                    Log.warnf("Skipping unparseable download-stats line: %s", line);
                }
            }
            Log.infof("Loaded %d download events.", events.size());
        } catch (IOException e) {
            Log.errorf(e, "Could not read download-stats log %s", file);
        }
    }

    /**
     * Records one fully completed download. Never throws: a stats-persistence failure must not
     * turn an already-delivered download into an error.
     */
    public void record(int id, String format, int part, long bytes) {
        var event = DownloadEvent.builder()
                .timestamp(ZonedDateTime.now())
                .id(id)
                .format(format)
                .part(part)
                .bytes(bytes)
                .build();
        try {
            var line = mapper.writeValueAsString(event) + System.lineSeparator();
            var path = config.statsLog().toPath();
            synchronized (writeLock) {
                if (path.getParent() != null) {
                    Files.createDirectories(path.getParent());
                }
                Files.writeString(path, line, StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            }
            events.add(event);
        } catch (IOException e) {
            Log.errorf(e, "Could not persist download event id=%d format=%s part=%d", id, format, part);
        }
    }

    /** Events with a timestamp inside {@code [from, to)}; a {@code null} bound is open. */
    private Stream<DownloadEvent> inRange(ZonedDateTime from, ZonedDateTime to) {
        return events.stream()
                .filter(e -> e.getTimestamp() != null)
                .filter(e -> (from == null || !e.getTimestamp().isBefore(from))
                        && (to == null || e.getTimestamp().isBefore(to)));
    }

    /** Breakdown by (recording, format, part). */
    public List<DownloadCount> getCounts() {
        return getCounts(null, null);
    }

    /** Breakdown by (recording, format, part), limited to {@code [from, to)}. */
    public List<DownloadCount> getCounts(ZonedDateTime from, ZonedDateTime to) {
        record Key(int id, String format, int part) {
        }
        return inRange(from, to)
                .collect(Collectors.groupingBy(
                        e -> new Key(e.getId(), e.getFormat(), e.getPart()), Collectors.counting()))
                .entrySet().stream()
                .map(e -> new DownloadCount(e.getKey().id(), e.getKey().format(), e.getKey().part(), e.getValue()))
                .toList();
    }

    /** Total downloads per recording. */
    public List<RecordingTotal> getTotalsByRecording() {
        return getTotalsByRecording(null, null);
    }

    /** Total downloads per recording, limited to {@code [from, to)}. */
    public List<RecordingTotal> getTotalsByRecording(ZonedDateTime from, ZonedDateTime to) {
        return inRange(from, to)
                .collect(Collectors.groupingBy(DownloadEvent::getId, Collectors.counting()))
                .entrySet().stream()
                .map(e -> new RecordingTotal(e.getKey(), e.getValue()))
                .toList();
    }

    /** Downloads per calendar month, chronologically ordered. Optionally filtered to one recording. */
    public List<MonthlyCount> getMonthly(Integer id) {
        return getSeries(null, null, id, Granularity.MONTH).stream()
                .map(b -> new MonthlyCount(b.bucket(), b.count()))
                .toList();
    }

    /**
     * Time series of download counts bucketed by {@code granularity} (in {@link #ZONE}),
     * chronologically ordered with empty buckets filled in, so charts show gaps as zero instead of
     * skipping them. Bounds are optional ({@code to} exclusive); without bounds the series spans
     * from the first to the last matching event. Optionally filtered to one recording.
     */
    public List<BucketCount> getSeries(ZonedDateTime from, ZonedDateTime to, Integer id, Granularity granularity) {
        Stream<DownloadEvent> stream = inRange(from, to);
        if (id != null) {
            stream = stream.filter(e -> e.getId() == id);
        }
        var counts = stream.collect(Collectors.groupingBy(
                e -> bucketOf(e.getTimestamp(), granularity), Collectors.counting()));

        LocalDate start = from != null ? from.withZoneSameInstant(ZONE).toLocalDate() : minDate(id);
        LocalDate endExclusive = to != null ? to.withZoneSameInstant(ZONE).toLocalDate() : maxDate(id);
        if (start == null || endExclusive == null) {
            return List.of();
        }
        var series = new LinkedHashMap<String, Long>();
        for (var day = start; day.isBefore(endExclusive); day = day.plusDays(1)) {
            series.putIfAbsent(bucketOf(day, granularity), 0L);
        }
        counts.forEach((bucket, count) -> series.merge(bucket, count, Long::sum));
        return series.entrySet().stream()
                .map(e -> new BucketCount(e.getKey(), e.getValue()))
                .toList();
    }

    private String bucketOf(ZonedDateTime timestamp, Granularity granularity) {
        return bucketOf(timestamp.withZoneSameInstant(ZONE).toLocalDate(), granularity);
    }

    private String bucketOf(LocalDate day, Granularity granularity) {
        return switch (granularity) {
            case DAY -> day.toString();
            case WEEK -> "%d-W%02d".formatted(
                    day.get(IsoFields.WEEK_BASED_YEAR), day.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR));
            case MONTH -> YearMonth.from(day).toString();
        };
    }

    /** Earliest event date (in {@link #ZONE}) of the optionally filtered events, or null if none. */
    private LocalDate minDate(Integer id) {
        return events.stream()
                .filter(e -> e.getTimestamp() != null && (id == null || e.getId() == id))
                .map(e -> e.getTimestamp().withZoneSameInstant(ZONE).toLocalDate())
                .min(LocalDate::compareTo).orElse(null);
    }

    /** Day after the latest event date (in {@link #ZONE}), as exclusive bound, or null if none. */
    private LocalDate maxDate(Integer id) {
        return events.stream()
                .filter(e -> e.getTimestamp() != null && (id == null || e.getId() == id))
                .map(e -> e.getTimestamp().withZoneSameInstant(ZONE).toLocalDate())
                .max(LocalDate::compareTo).map(d -> d.plusDays(1)).orElse(null);
    }

    /** Aggregate summary over all events. */
    public Overview getOverview() {
        return getOverview(null, null);
    }

    /** Aggregate summary over the events in {@code [from, to)}. */
    public Overview getOverview(ZonedDateTime from, ZonedDateTime to) {
        long total = 0;
        long bytes = 0;
        var ids = new java.util.HashSet<Integer>();
        ZonedDateTime first = null;
        ZonedDateTime last = null;
        for (var e : (Iterable<DownloadEvent>) inRange(from, to)::iterator) {
            total++;
            bytes += e.getBytes();
            ids.add(e.getId());
            var ts = e.getTimestamp();
            if (first == null || ts.isBefore(first)) {
                first = ts;
            }
            if (last == null || ts.isAfter(last)) {
                last = ts;
            }
        }
        return new Overview(total, ids.size(), bytes, first, last);
    }
}
