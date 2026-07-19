package org.radiomuseum.cohiradia.meta.sdruno;

import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.ZoneId;
import java.time.ZonedDateTime;

class SdrUnoHeadersTest {

    @Test
    public void riffTest() {
        var headers = SdrUnoHeaders.create(new File("src/test/data/sdruno-1.header"));
        Assertions.assertThat(headers.riff().filesize()).isEqualTo(53029072L);
        Assertions.assertThat(headers.riff().chunkId()).isEqualTo("RIFF");
        Assertions.assertThat(headers.riff().wave()).isEqualTo("WAVE");
    }

    @Test
    public void fmtTest() {
        var headers = SdrUnoHeaders.create(new File("src/test/data/sdruno-1.header"));
        Assertions.assertThat(headers.fmt().nSamplesPerSec()).isEqualTo(150000);
        Assertions.assertThat(headers.fmt().chunkId()).isEqualTo("fmt ");
        Assertions.assertThat(headers.fmt().chunkSize()).isEqualTo(16);
        Assertions.assertThat(headers.fmt().formatTag()).isEqualTo((short) 1);
        Assertions.assertThat(headers.fmt().nAvgBytesPerSec()).isEqualTo(600000);
        Assertions.assertThat(headers.fmt().nChannels()).isEqualTo((short) 2);
        Assertions.assertThat(headers.fmt().nBitsPerSample()).isEqualTo((short) 16);
        Assertions.assertThat(headers.fmt().nBlockAlign()).isEqualTo((short) 4);
    }

    @Test
    public void auxiTest() {
        var headers = SdrUnoHeaders.create(new File("src/test/data/sdruno-1.header"));
        Assertions.assertThat(headers.auxi().centerFreq()).isEqualTo(220000);
        Assertions.assertThat(headers.auxi().startTime()).isEqualTo(ZonedDateTime.of(2022, 6, 11, 21, 9, 40, 137 * 1_000_000, ZoneId.of("UTC")));
        Assertions.assertThat(headers.auxi().stopTime()).isEqualTo(ZonedDateTime.of(2022, 6, 11, 21, 11, 9, 139 * 1_000_000, ZoneId.of("UTC")));
        Assertions.assertThat(headers.auxi().bandwidth()).isEqualTo(0);
        Assertions.assertThat(headers.auxi().adFrequency()).isEqualTo(0);
        Assertions.assertThat(headers.auxi().ifFrequency()).isEqualTo(0);
        Assertions.assertThat(headers.auxi().iqOffset()).isEqualTo(0);
        Assertions.assertThat(headers.auxi().nextfilename()).isEqualTo("");
    }

    @Test
    public void dataTest() {
        var headers = SdrUnoHeaders.create(new File("src/test/data/sdruno-1.header"));
        Assertions.assertThat(headers.data().fileSize()).isEqualTo(53028864L);
    }

    @Test
    void roundtrip() {
        var headers = SdrUnoHeaders.create(new File("src/test/data/sdruno-1.header"));
        System.out.println(headers);
        var serialized = headers.toByteArray();
        var original = SdrUnoHeaders.readHeaders(new File("src/test/data/sdruno-1.header"));
        Assertions.assertThat(original).isEqualTo(serialized);
    }

    /** The RIFF size must cover WAVE tag, fmt, auxi, data chunk header and payload (file - 8). */
    @Test
    void createHeaderWritesRiffSizeIncludingDataChunkHeader(@TempDir Path tmp) throws Exception {
        var start = ZonedDateTime.of(2021, 1, 1, 10, 0, 0, 0, ZoneId.of("UTC"));
        byte[] header = SdrUnoHeaders.createHeader(1000, 1_000_000, 2_000_000, "", start, start.plusHours(1));
        var file = writeWav(tmp, header, 1000);

        var parsed = SdrUnoHeaders.create(file);
        Assertions.assertThat(parsed.riff().filesize()).isEqualTo(file.length() - 8);
        Assertions.assertThat(parsed.data().fileSize()).isEqualTo(1000);
    }

    /** Auxi times are stored as UTC: a +01:00 input must come back as the same instant. */
    @Test
    void createHeaderNormalizesTimesToUtc(@TempDir Path tmp) throws Exception {
        var localStart = ZonedDateTime.of(2021, 1, 1, 10, 0, 0, 0, ZoneId.of("+01:00"));
        byte[] header = SdrUnoHeaders.createHeader(1000, 1_000_000, 2_000_000, "", localStart, localStart.plusHours(1));
        var file = writeWav(tmp, header, 1000);

        var parsed = SdrUnoHeaders.create(file);
        Assertions.assertThat(parsed.auxi().startTime().toInstant()).isEqualTo(localStart.toInstant());
        Assertions.assertThat(parsed.auxi().stopTime().toInstant()).isEqualTo(localStart.plusHours(1).toInstant());
    }

    private static File writeWav(Path tmp, byte[] header, int payloadSize) throws Exception {
        var file = tmp.resolve("test.wav");
        Files.write(file, header);
        Files.write(file, new byte[payloadSize], StandardOpenOption.APPEND);
        return file.toFile();
    }
}