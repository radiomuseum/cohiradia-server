package org.radiomuseum.cohiradia.server.repositories;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.quarkus.runtime.annotations.RegisterForReflection;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.ZonedDateTime;

/**
 * One successfully completed recording download, persisted as a single JSON line
 * in the append-only download-stats log.
 */
@Builder
@Data
@NoArgsConstructor
@AllArgsConstructor(access = AccessLevel.PRIVATE)
@RegisterForReflection
public class DownloadEvent {

    @JsonProperty("timestamp")
    private ZonedDateTime timestamp;

    /** Recording id. */
    @JsonProperty("id")
    private int id;

    /** Delivered format: {@code wav}, {@code zip} or {@code dat}. */
    @JsonProperty("format")
    private String format;

    /** Part index for {@code wav}; {@code -1} for whole-recording downloads (zip/dat). */
    @JsonProperty("part")
    private int part;

    /** Nominal size of the recording data delivered, in bytes. */
    @JsonProperty("bytes")
    private long bytes;
}
