package org.radiomuseum.cohiradia.meta.descriptor;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.experimental.Accessors;

import java.text.NumberFormat;
import java.time.ZonedDateTime;

// No-arg + private all-args constructor (MetaData pattern): Jackson must be able to deserialize
// without the parameter-names module, which the CLI runtime does not ship.
@Builder
@Data
@NoArgsConstructor
@AllArgsConstructor(access = AccessLevel.PRIVATE)
@Accessors(fluent = true)
public class RecordingPartDescriptor {

    @JsonProperty(value = "start-date")
    private ZonedDateTime startDate;
    @JsonProperty(value = "name")
    private String name;
    @JsonProperty(value = "size")
    private long size;
    /**
     * Duration in {@link java.time.temporal.ChronoUnit#MILLIS}.
     */
    @JsonProperty(value = "duration")
    private long duration;

    @JsonProperty(value = "url")
    private String url;

    // Checksum fields written by the indexer (or the transformer while creating the part). All
    // four are required for the resumable virtual-zip download; absent fields mean "not indexed
    // yet". Unlike the curated {@code size} (historically payload OR file size depending on the
    // writer), {@code file-size-bytes} is always the exact on-disk length.

    /** CRC-32 of the whole part file ({@code java.util.zip.CRC32}), 8 uppercase hex chars. */
    @JsonProperty(value = "crc32")
    private String crc32;
    /** SHA-256 of the whole part file, 64 lowercase hex chars. */
    @JsonProperty(value = "sha256")
    private String sha256;
    /** File mtime (epoch millis) at indexing time; used for staleness detection. */
    @JsonProperty(value = "mtime-epoch-ms")
    private Long mtimeEpochMs;
    /** Exact on-disk file length at indexing time; basis for the virtual-zip layout. */
    @JsonProperty(value = "file-size-bytes")
    private Long fileSizeBytes;

    /** True when all indexer fields are present, i.e. the part can serve resumable zip downloads. */
    @JsonIgnore
    public boolean hasChecksums() {
        return crc32 != null && !crc32.isBlank()
                && sha256 != null && !sha256.isBlank()
                && mtimeEpochMs != null
                && fileSizeBytes != null;
    }

    public String sizeAsGB() {
        var format = NumberFormat.getNumberInstance();
        format.setMaximumFractionDigits(2);
        return format.format(((double) size / 1024 / 1024 / 1024));
    }
}
