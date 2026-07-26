package org.radiomuseum.cohiradia.meta.sdruno;

import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.ToString;
import lombok.experimental.Accessors;
import org.radiomuseum.cohiradia.meta.utils.ByteArrayBuilder;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.time.ZonedDateTime;
import java.util.Arrays;

@Builder
@Data
@AllArgsConstructor(access = AccessLevel.PRIVATE)
@Accessors(fluent = true)
@ToString
public class SdrUnoHeaders {

    public final static int HEADER_SIZE = 216;

    private RiffHeader riff;
    private FmtHeader fmt;
    private AuxiHeader auxi;
    private DataHeader data;

    static byte[] readHeaders(File file) {
        try (InputStream is = Files.newInputStream(file.toPath(), StandardOpenOption.READ)) {
            // readNBytes keeps reading until HEADER_SIZE bytes or EOF — a single read() may
            // legally return fewer bytes even when the file is large enough.
            byte[] header = is.readNBytes(HEADER_SIZE);
            if (header.length != HEADER_SIZE) {
                throw new RuntimeException("Could not extract full header from %s (%d of %d bytes)."
                        .formatted(file, header.length, HEADER_SIZE));
            }
            return header;
        } catch (IOException ioe) {
            throw new RuntimeException("Could not read headers from " + file + ".", ioe);
        }
    }

    public static SdrUnoHeaders create(File file) {
        byte[] header = readHeaders(file);

        try {
            return SdrUnoHeaders.builder()
                    .riff(RiffHeader.create(Arrays.copyOfRange(header, 0, 12)))
                    .fmt(FmtHeader.create(Arrays.copyOfRange(header, 12, 36)))
                    .auxi(AuxiHeader.create(Arrays.copyOfRange(header, 36, 36 + 172)))
                    .data(DataHeader.create(Arrays.copyOfRange(header, 36 + 172, 36 + 172 + 8)))
                    .build();
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(file + ": " + e.getMessage(), e);
        }
    }

    public static byte[] createHeader(long payloadSize, int centerFrequency, int samplesPerSecond, String filename, ZonedDateTime start, ZonedDateTime end) {

        // RIFF chunk size = everything after the 8-byte RIFF preamble: "WAVE" tag, fmt chunk,
        // auxi chunk, data chunk header and the payload itself.
        var riff = RiffHeader.builder()
                .filesize(4 + FmtHeader.length() + AuxiHeader.length() + DataHeader.length() + payloadSize)
                .build();
        var fmt = FmtHeader.builder()
                .nSamplesPerSec(samplesPerSecond)
                .nAvgBytesPerSec(samplesPerSecond * 2 * 2) //1. 2: Channels, 1. 2: Bytes pro Sample pro Channel
                .build();
        var auxi = AuxiHeader.builder()
                .startTime(start)
                .stopTime(end)
                .centerFreq(centerFrequency)
                .nextfilename(filename).build();
        var data = DataHeader.builder().fileSize(payloadSize).build();

        ByteArrayBuilder builder = ByteArrayBuilder.create(216);
        builder.append(riff.toByteArray());
        builder.append(fmt.toByteArray());
        builder.append(auxi.toByteArray());
        builder.append(data.toByteArray());
        return builder.toByteArray();
    }

    public byte[] toByteArray() {
        ByteArrayBuilder builder = ByteArrayBuilder.create(216);
        builder.append(this.riff().toByteArray());
        builder.append(this.fmt().toByteArray());
        builder.append(this.auxi().toByteArray());
        builder.append(this.data().toByteArray());
        return builder.toByteArray();
    }
}
