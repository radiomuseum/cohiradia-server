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
import java.time.YearMonth;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.TreeMap;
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

    /** Breakdown by (recording, format, part). */
    public List<DownloadCount> getCounts() {
        record Key(int id, String format, int part) {
        }
        return events.stream()
                .collect(Collectors.groupingBy(
                        e -> new Key(e.getId(), e.getFormat(), e.getPart()), Collectors.counting()))
                .entrySet().stream()
                .map(e -> new DownloadCount(e.getKey().id(), e.getKey().format(), e.getKey().part(), e.getValue()))
                .toList();
    }

    /** Total downloads per recording. */
    public List<RecordingTotal> getTotalsByRecording() {
        return events.stream()
                .collect(Collectors.groupingBy(DownloadEvent::getId, Collectors.counting()))
                .entrySet().stream()
                .map(e -> new RecordingTotal(e.getKey(), e.getValue()))
                .toList();
    }

    /** Downloads per calendar month, chronologically ordered. Optionally filtered to one recording. */
    public List<MonthlyCount> getMonthly(Integer id) {
        Stream<DownloadEvent> stream = events.stream();
        if (id != null) {
            stream = stream.filter(e -> e.getId() == id);
        }
        return stream
                .collect(Collectors.groupingBy(
                        e -> YearMonth.from(e.getTimestamp()).toString(), TreeMap::new, Collectors.counting()))
                .entrySet().stream()
                .map(e -> new MonthlyCount(e.getKey(), e.getValue()))
                .toList();
    }

    /** Aggregate summary over all events. */
    public Overview getOverview() {
        long total = 0;
        long bytes = 0;
        var ids = new java.util.HashSet<Integer>();
        ZonedDateTime first = null;
        ZonedDateTime last = null;
        for (var e : events) {
            total++;
            bytes += e.getBytes();
            ids.add(e.getId());
            var ts = e.getTimestamp();
            if (ts != null) {
                if (first == null || ts.isBefore(first)) {
                    first = ts;
                }
                if (last == null || ts.isAfter(last)) {
                    last = ts;
                }
            }
        }
        return new Overview(total, ids.size(), bytes, first, last);
    }
}
