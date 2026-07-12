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
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.LongAdder;

/**
 * Persists successful recording downloads to an append-only JSON-Lines log and keeps an
 * in-memory aggregate for querying. Only fully delivered downloads are recorded (the caller
 * invokes {@link #record} after the response body has been streamed without error).
 */
@ApplicationScoped
public class DownloadStatsRepository {

    @Inject
    ApplicationConfiguration config;

    private final ObjectMapper mapper = JacksonFactory.createJsonMapper();
    private final ConcurrentMap<CountKey, LongAdder> counts = new ConcurrentHashMap<>();
    private final Object writeLock = new Object();

    /** Aggregation key: a distinct (recording, format, part) combination. */
    public record CountKey(int id, String format, int part) {
    }

    /** A single aggregated download count. */
    public record DownloadCount(int id, String format, int part, long count) {
    }

    @Startup
    public void init() {
        counts.clear();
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
                    apply(mapper.readValue(line, DownloadEvent.class));
                } catch (Exception e) {
                    Log.warnf("Skipping unparseable download-stats line: %s", line);
                }
            }
            Log.infof("Loaded download stats: %d distinct (id, format, part) entries.", counts.size());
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
            apply(event);
        } catch (IOException e) {
            Log.errorf(e, "Could not persist download event id=%d format=%s part=%d", id, format, part);
        }
    }

    /** Snapshot of all aggregated counts. */
    public List<DownloadCount> getCounts() {
        var result = new ArrayList<DownloadCount>();
        counts.forEach((key, adder) ->
                result.add(new DownloadCount(key.id(), key.format(), key.part(), adder.sum())));
        return result;
    }

    private void apply(DownloadEvent event) {
        counts.computeIfAbsent(new CountKey(event.getId(), event.getFormat(), event.getPart()),
                k -> new LongAdder()).increment();
    }
}
