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
 * Read-only chunk-scanning parser for wav files that are not in the fixed SDRuno layout. Two
 * families exist in practice: RF64 (EBU Tech 3306, the 64-bit RIFF variant SDR recorders switch to
 * when a recording exceeds 4 GB, e.g. SDRconnect — size fields hold the sentinel 0xFFFFFFFF, the
 * real 64-bit sizes live in a mandatory 'ds64' chunk) and plain RIFF files with a foreign chunk
 * set (SDR Console writes a 'rcvr' chunk instead of 'auxi', fmt may be extended). Chunk order is
 * not fixed; unknown chunks are skipped. Start time and center frequency often only exist in the
 * filename. The cohiradia archive itself stays in SDRuno format; this parser exists so tooling can
 * inspect and convert such source files.
 */
@Builder
@Data
@AllArgsConstructor(access = AccessLevel.PRIVATE)
@Accessors(fluent = true)
@ToString
public class ForeignWavHeaders {

    /** Chunks are only scanned within this prefix; real headers end far below it. */
    static final int MAX_HEADER_SCAN = 64 * 1024;

    public static final long SIZE_SENTINEL = 0xFFFFFFFFL;

    /** "RIFF" or "RF64". */
    private String format;
    private long riffSize;
    /**
     * As claimed by the header: for RF64 the real 64-bit size from ds64; for RIFF the raw 32-bit
     * data chunk size, which foreign recorders may leave as 0 or the sentinel — callers must fall
     * back to the file length then.
     */
    private long dataSize;
    private long sampleCount;
    private FmtHeader fmt;
    private AuxiHeader auxi; // null when the file has no SDRuno-style auxi chunk
    private long dataOffset;

    public boolean isRf64() {
        return "RF64".equals(format);
    }

    public static boolean isRf64(File file) {
        try (InputStream is = Files.newInputStream(file.toPath(), StandardOpenOption.READ)) {
            byte[] tag = is.readNBytes(4);
            return tag.length == 4 && "RF64".equals(new String(tag, StandardCharsets.ISO_8859_1));
        } catch (IOException ioe) {
            return false;
        }
    }

    public static ForeignWavHeaders create(File file) {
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

    static ForeignWavHeaders parse(byte[] header) {
        if (header.length < 12) {
            throw new IllegalArgumentException("File too short for a wav header (%d bytes).".formatted(header.length));
        }
        var format = new String(header, 0, 4, StandardCharsets.ISO_8859_1);
        if (!"RIFF".equals(format) && !"RF64".equals(format)) {
            throw new IllegalArgumentException("Not a wav file: expected chunk tag 'RIFF' or 'RF64', found '%s'."
                    .formatted(format));
        }
        boolean rf64 = "RF64".equals(format);
        ChunkTag.require(header, 8, "WAVE");

        Long riffSize = rf64 ? null : ByteUtils.bytesToUint(header, 4) & 0xFFFFFFFFL;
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
                case "fmt " -> fmt = parseFmt(header, pos, chunkSize);
                case "auxi" -> {
                    // Some recorders do write an SDRuno-style auxi chunk; keep it when it has the
                    // known layout, skip foreign variants (read-only, no need to fail).
                    if (chunkSize == 164 && pos + AuxiHeader.length() <= header.length) {
                        auxi = AuxiHeader.create(Arrays.copyOfRange(header, (int) pos, (int) pos + AuxiHeader.length()));
                    }
                }
                case "data" -> {
                    if (rf64 && riffSize == null) {
                        throw new IllegalArgumentException("Not an RF64 wav: no ds64 chunk before the data chunk.");
                    }
                    if (fmt == null) {
                        throw new IllegalArgumentException("No fmt chunk before the data chunk.");
                    }
                    return ForeignWavHeaders.builder()
                            .format(format)
                            .riffSize(riffSize)
                            .dataSize(rf64 && chunkSize == SIZE_SENTINEL ? ds64DataSize : chunkSize)
                            .sampleCount(sampleCount)
                            .fmt(fmt)
                            .auxi(auxi)
                            .dataOffset(pos + 8)
                            .build();
                }
                default -> {
                    // unknown chunk (rcvr, bext, JUNK, LIST, ...) — skip
                }
            }
            pos += 8 + chunkSize + (chunkSize & 1); // chunks are word-aligned
        }
        throw new IllegalArgumentException("No data chunk found in the first %d bytes.".formatted(header.length));
    }

    /**
     * Unlike {@link FmtHeader#create}, extended fmt chunks (18 bytes with cbSize, 40-byte
     * WAVE_FORMAT_EXTENSIBLE) are accepted — only the 16 standard payload bytes are interpreted,
     * this parser never writes headers back. Callers must judge formatTag themselves (extensible
     * files carry 0xFFFE there).
     */
    private static FmtHeader parseFmt(byte[] header, long pos, long chunkSize) {
        if (chunkSize < 16 || pos + 8 + 16 > header.length) {
            throw new IllegalArgumentException("Invalid fmt chunk (size %d).".formatted(chunkSize));
        }
        int p = (int) pos + 8;
        return FmtHeader.builder()
                .chunkSize((int) chunkSize)
                .formatTag(ByteUtils.bytesToShort(header, p))
                .nChannels(ByteUtils.bytesToShort(header, p + 2))
                .nSamplesPerSec(ByteUtils.bytesToUint(header, p + 4))
                .nAvgBytesPerSec(ByteUtils.bytesToUint(header, p + 8))
                .nBlockAlign(ByteUtils.bytesToShort(header, p + 12))
                .nBitsPerSample(ByteUtils.bytesToShort(header, p + 14))
                .build();
    }
}
