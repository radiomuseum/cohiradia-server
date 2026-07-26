package org.radiomuseum.cohiradia.meta.sdruno;

import lombok.Builder;
import lombok.Data;
import lombok.ToString;
import lombok.experimental.Accessors;
import org.radiomuseum.cohiradia.meta.utils.ByteArrayBuilder;
import org.radiomuseum.cohiradia.meta.utils.ByteUtils;

import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Arrays;
import java.util.Objects;

@Data
@Builder
@ToString
@Accessors(fluent = true)
public class AuxiHeader {

    @Builder.Default
    private String chunkId = "auxi"; // ="auxi" (chunk rfspace)
    @Builder.Default
    private int chunkSize = 164; // lunghezza del chunk
    private ZonedDateTime startTime; // ANMERKUNG: das sind einfach 8 short integers intereinander
    private ZonedDateTime stopTime; // ANMERKUNG: das sind einfach 8 short integers intereinander
    private int centerFreq; //receiver center frequency, DWORD = long !
    @Builder.Default
    private int adFrequency = 0; //A/D sample frequency before downsampling
    @Builder.Default
    private int ifFrequency = 0; //IF freq if an external down converter is used
    @Builder.Default
    private int bandwidth = 0; //displayable BW if you want to limit the display to less than Nyquist band
    @Builder.Default
    private int iqOffset = 0; //DC offset of the I and Q channels in 1/1000's of a count
    @Builder.Default
    private int unused2 = 0; // used to mark demo files & RSP special files, otherwise zero
    @Builder.Default
    private int unused3 = 0;
    @Builder.Default
    private int unused4 = 0; // used by HDSDR for 64 bit tuning "CenterFrqLo"
    @Builder.Default
    private int unused5 = 0; // used by HDSDR for 64 bit tuning "CenterFrqHi"
    @Builder.Default
    private String nextfilename = "";

    public static AuxiHeader create(byte[] auxiHeader) {
        Objects.requireNonNull(auxiHeader);
        if (auxiHeader.length != length()) {
            throw new IllegalArgumentException(String.format("ByteArray must be %s bytes long.", length()));
        }

        var chunkId = ChunkTag.require(auxiHeader, 0, "auxi");
        var chunkSize = ByteUtils.bytesToUint(auxiHeader, 4);
        if (chunkSize != 164) {
            // A different auxi size (e.g. the 68-byte SpectraVue variant without nextfilename)
            // would shift the data chunk offset.
            throw new IllegalArgumentException(
                    "Not an SDRuno auxi chunk: chunk size %d, expected 164.".formatted(chunkSize));
        }
        return AuxiHeader.builder()
                .chunkId(chunkId)
                .chunkSize(chunkSize)
                .startTime(parseSystemTime(auxiHeader, 8))
                .stopTime(parseSystemTime(auxiHeader, 24))
                .centerFreq(ByteUtils.bytesToUint(auxiHeader, 40))
                .adFrequency(ByteUtils.bytesToUint(auxiHeader, 44))
                .ifFrequency(ByteUtils.bytesToUint(auxiHeader, 48))
                .bandwidth(ByteUtils.bytesToUint(auxiHeader, 52))
                .iqOffset(ByteUtils.bytesToUint(auxiHeader, 56))
                .unused2(ByteUtils.bytesToUint(auxiHeader, 60))
                .unused3(ByteUtils.bytesToUint(auxiHeader, 64))
                .unused4(ByteUtils.bytesToUint(auxiHeader, 68))
                .unused5(ByteUtils.bytesToUint(auxiHeader, 72))
                .nextfilename(parseNextFilename(auxiHeader))
                .build();
    }

    /**
     * The 96-byte field is NUL-terminated; bytes after the terminator may contain leftover
     * recorder buffer content and must not become part of the name.
     */
    private static String parseNextFilename(byte[] auxiHeader) {
        var field = Arrays.copyOfRange(auxiHeader, 76, 76 + 96);
        int end = 0;
        while (end < field.length && field[end] != 0) {
            end++;
        }
        return new String(field, 0, end, StandardCharsets.UTF_8).trim();
    }

    /**
     * Windows SYSTEMTIME (UTC): year, month, day-of-week (ignored), day, hour, minute, second,
     * milliseconds as shorts. Returns null for zeroed or corrupt values (real archive files exist
     * with day = 0) instead of throwing — callers decide how to handle missing times, and repair
     * tooling must be able to open such files in the first place.
     */
    private static ZonedDateTime parseSystemTime(byte[] header, int offset) {
        try {
            return ZonedDateTime.of(
                    ByteUtils.bytesToShort(header, offset),
                    ByteUtils.bytesToShort(header, offset + 2),
                    ByteUtils.bytesToShort(header, offset + 6),
                    ByteUtils.bytesToShort(header, offset + 8),
                    ByteUtils.bytesToShort(header, offset + 10),
                    ByteUtils.bytesToShort(header, offset + 12),
                    (int) ByteUtils.bytesToShort(header, offset + 14) * 1_000_000, ZoneId.of("UTC"));
        } catch (DateTimeException e) {
            return null;
        }
    }

    public byte[] toByteArray() {
        return ByteArrayBuilder.create(length())
                .append(chunkId())
                .append(chunkSize())
                .append(startTime())
                .append(stopTime())
                .append(centerFreq())
                .append(adFrequency())
                .append(ifFrequency())
                .append(bandwidth())
                .append(iqOffset())
                .append(unused2())
                .append(unused3())
                .append(unused4())
                .append(unused5())
                .append(nextfilename(), 96)
                .toByteArray();
    }

    public static int length() {
        return 172;
    }
}
