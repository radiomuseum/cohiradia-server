package org.radiomuseum.cohiradia.meta.sdruno;

import lombok.Builder;
import lombok.Data;
import lombok.ToString;
import lombok.experimental.Accessors;
import org.radiomuseum.cohiradia.meta.utils.ByteArrayBuilder;
import org.radiomuseum.cohiradia.meta.utils.ByteUtils;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Objects;


@Data
@Builder
@ToString
@Accessors(fluent = true)
public class RiffHeader {

    @Builder.Default
    private String chunkId = "RIFF";
    long filesize;
    @Builder.Default
    private String wave = "WAVE";

    public static RiffHeader create(byte[] riffHeader) {
        Objects.requireNonNull(riffHeader);
        if (riffHeader.length != length()) {
            throw new IllegalArgumentException(String.format("ByteArray must be %s bytes long.", length()));
        }

        if ("RF64".equals(new String(riffHeader, 0, 4, StandardCharsets.ISO_8859_1))) {
            // Without this hint the generic tag error is cryptic for the most common foreign
            // format: SDRconnect switches to RF64 (64-bit sizes) for recordings > 4 GB.
            throw new IllegalArgumentException(
                    "RF64 wav (64-bit sizes, written e.g. by SDRconnect for recordings > 4 GB) — not an SDRuno RIFF file.");
        }

        return RiffHeader.builder()
                .chunkId(ChunkTag.require(riffHeader, 0, "RIFF"))
                .filesize(ByteUtils.bytesToLong(Arrays.copyOfRange(riffHeader, 4, 8)))
                .wave(ChunkTag.require(riffHeader, 8, "WAVE"))
                .build();
    }

    public byte[] toByteArray() {
        return ByteArrayBuilder.create(length())
                .append(chunkId())
                .append(filesize())
                .append(wave())
                .toByteArray();
    }

    public static int length() {
        return 12;
    }


}
