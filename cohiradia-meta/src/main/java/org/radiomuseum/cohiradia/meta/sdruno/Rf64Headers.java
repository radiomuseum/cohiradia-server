package org.radiomuseum.cohiradia.meta.sdruno;

import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.ToString;
import lombok.experimental.Accessors;
import org.radiomuseum.cohiradia.meta.utils.ByteUtils;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;

/**
 * Read-only parser for RF64 wav files (EBU Tech 3306), the 64-bit RIFF variant SDR recorders
 * switch to when a recording exceeds 4 GB (e.g. SDRconnect). Differences to the SDRuno layout
 * parsed by {@link SdrUnoHeaders}: the RF64 and data chunk size fields hold the sentinel
 * 0xFFFFFFFF and the real 64-bit sizes live in a mandatory 'ds64' chunk, the chunk order is not
 * fixed, and SDRconnect writes no 'auxi' chunk at all — start time and center frequency only
 * exist in the filename. The cohiradia archive itself stays in SDRuno format; this parser exists
 * so tooling can inspect such source files.
 */
@Builder
@Data
@AllArgsConstructor(access = AccessLevel.PRIVATE)
@Accessors(fluent = true)
@ToString
public class Rf64Headers {

    /** Chunks are only scanned within this prefix; real headers end far below it. */
    static final int MAX_HEADER_SCAN = 64 * 1024;

    private static final long SIZE_SENTINEL = 0xFFFFFFFFL;

    private long riffSize;
    private long dataSize;
    private long sampleCount;
    private FmtHeader fmt;
    private AuxiHeader auxi; // null when the file has no auxi chunk (SDRconnect)
    private long dataOffset;

    public static boolean isRf64(File file) {
        try (InputStream is = Files.newInputStream(file.toPath(), StandardOpenOption.READ)) {
            byte[] tag = is.readNBytes(4);
            return tag.length == 4 && "RF64".equals(new String(tag, StandardCharsets.ISO_8859_1));
        } catch (IOException ioe) {
            return false;
        }
    }

    public static Rf64Headers create(File file) {
        byte[] header;
        try (InputStream is = Files.newInputStream(file.toPath(), StandardOpenOption.READ)) {
            header = is.readNBytes(MAX_HEADER_SCAN);
        } catch (IOException ioe) {
            throw new RuntimeException("Could not read headers from " + file + ".", ioe);
        }
        try {
            return parse(header);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(file + ": " + e.getMessage(), e);
        }
    }

    static Rf64Headers parse(byte[] header) {
        if (header.length < 12) {
            throw new IllegalArgumentException("File too short for an RF64 header (%d bytes).".formatted(header.length));
        }
        ChunkTag.require(header, 0, "RF64");
        ChunkTag.require(header, 8, "WAVE");

        Long riffSize = null;
        long ds64DataSize = 0;
        long sampleCount = 0;
        FmtHeader fmt = null;
        AuxiHeader auxi = null;

        long pos = 12;
        while (pos + 8 <= header.length) {
            var tag = new String(header, (int) pos, 4, StandardCharsets.ISO_8859_1);
            long chunkSize = ByteUtils.bytesToUint(header, (int) pos + 4) & 0xFFFFFFFFL;
            switch (tag) {
                case "ds64" -> {
                    if (chunkSize < 28 || pos + 8 + 28 > header.length) {
                        throw new IllegalArgumentException("Invalid ds64 chunk (size %d).".formatted(chunkSize));
                    }
                    riffSize = ByteUtils.bytesToLong64(header, (int) pos + 8);
                    ds64DataSize = ByteUtils.bytesToLong64(header, (int) pos + 16);
                    sampleCount = ByteUtils.bytesToLong64(header, (int) pos + 24);
                }
                case "fmt " -> {
                    if (pos + FmtHeader.length() > header.length) {
                        throw new IllegalArgumentException("Truncated fmt chunk.");
                    }
                    fmt = FmtHeader.create(Arrays.copyOfRange(header, (int) pos, (int) pos + FmtHeader.length()));
                }
                case "auxi" -> {
                    // Some recorders do write an SDRuno-style auxi chunk into RF64 files; keep it
                    // when it has the known layout, skip foreign variants (read-only, no need to fail).
                    if (chunkSize == 164 && pos + AuxiHeader.length() <= header.length) {
                        auxi = AuxiHeader.create(Arrays.copyOfRange(header, (int) pos, (int) pos + AuxiHeader.length()));
                    }
                }
                case "data" -> {
                    if (riffSize == null) {
                        throw new IllegalArgumentException("Not an RF64 wav: no ds64 chunk before the data chunk.");
                    }
                    if (fmt == null) {
                        throw new IllegalArgumentException("No fmt chunk before the data chunk.");
                    }
                    return Rf64Headers.builder()
                            .riffSize(riffSize)
                            .dataSize(chunkSize == SIZE_SENTINEL ? ds64DataSize : chunkSize)
                            .sampleCount(sampleCount)
                            .fmt(fmt)
                            .auxi(auxi)
                            .dataOffset(pos + 8)
                            .build();
                }
                default -> {
                    // unknown chunk (bext, JUNK, ...) — skip
                }
            }
            pos += 8 + chunkSize + (chunkSize & 1); // chunks are word-aligned
        }
        throw new IllegalArgumentException("No data chunk found in the first %d bytes.".formatted(header.length));
    }
}
