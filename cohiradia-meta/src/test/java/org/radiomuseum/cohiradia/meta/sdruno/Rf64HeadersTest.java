package org.radiomuseum.cohiradia.meta.sdruno;

import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZoneId;
import java.time.ZonedDateTime;

/**
 * RF64 test headers are built synthetically: RF64/WAVE preamble, minimal ds64 chunk (28 bytes),
 * 16-byte fmt chunk and a data chunk carrying the 0xFFFFFFFF size sentinel — the layout
 * SDRconnect writes for recordings > 4 GB.
 */
class Rf64HeadersTest {

    private static final long RIFF_SIZE = 5_000_000_100L;
    private static final long DATA_SIZE = 5_000_000_000L;
    private static final long SAMPLE_COUNT = 1_250_000_000L;

    @Test
    void minimalRf64HeaderParses() {
        var headers = Rf64Headers.parse(minimalHeader());

        Assertions.assertThat(headers.riffSize()).isEqualTo(RIFF_SIZE);
        Assertions.assertThat(headers.dataSize()).isEqualTo(DATA_SIZE);
        Assertions.assertThat(headers.sampleCount()).isEqualTo(SAMPLE_COUNT);
        Assertions.assertThat(headers.fmt().nSamplesPerSec()).isEqualTo(2_000_000);
        Assertions.assertThat(headers.fmt().nAvgBytesPerSec()).isEqualTo(8_000_000);
        Assertions.assertThat(headers.fmt().nChannels()).isEqualTo((short) 2);
        Assertions.assertThat(headers.auxi()).isNull();
        // 12 preamble + 36 ds64 + 24 fmt + 8 data chunk header
        Assertions.assertThat(headers.dataOffset()).isEqualTo(80);
    }

    /** Files < 4 GB may carry a real 32-bit data size instead of the sentinel. */
    @Test
    void real32BitDataSizeWinsOverDs64() {
        var b = buffer(128);
        putPreamble(b);
        putDs64(b);
        putFmt(b);
        putTag(b, "data");
        b.putInt(1234);

        Assertions.assertThat(Rf64Headers.parse(b.array()).dataSize()).isEqualTo(1234);
    }

    /** Chunk order is not fixed and unknown chunks (bext, JUNK, ...) must be skipped word-aligned. */
    @Test
    void unknownOddSizedChunkIsSkippedWithPadding() {
        var b = buffer(160);
        putPreamble(b);
        putTag(b, "JUNK");
        b.putInt(3); // odd size: consumes 3 payload bytes + 1 pad byte
        b.put(new byte[4]);
        putDs64(b);
        putFmt(b);
        putDataSentinel(b);

        var headers = Rf64Headers.parse(b.array());
        Assertions.assertThat(headers.dataSize()).isEqualTo(DATA_SIZE);
        Assertions.assertThat(headers.dataOffset()).isEqualTo(80 + 12);
    }

    @Test
    void sdrUnoStyleAuxiChunkIsParsed() {
        var start = ZonedDateTime.of(2026, 7, 1, 20, 0, 0, 0, ZoneId.of("UTC"));
        var auxi = AuxiHeader.builder()
                .startTime(start)
                .stopTime(start.plusHours(1))
                .centerFreq(720_000)
                .nextfilename("")
                .build();
        var b = buffer(320);
        putPreamble(b);
        putDs64(b);
        putFmt(b);
        b.put(auxi.toByteArray());
        putDataSentinel(b);

        var headers = Rf64Headers.parse(b.array());
        Assertions.assertThat(headers.auxi()).isNotNull();
        Assertions.assertThat(headers.auxi().centerFreq()).isEqualTo(720_000);
        Assertions.assertThat(headers.auxi().startTime()).isEqualTo(start);
    }

    /** Foreign auxi variants (e.g. the 68-byte SpectraVue layout) are skipped, not fatal. */
    @Test
    void foreignAuxiVariantIsSkipped() {
        var b = buffer(192);
        putPreamble(b);
        putDs64(b);
        putFmt(b);
        putTag(b, "auxi");
        b.putInt(68);
        b.put(new byte[68]);
        putDataSentinel(b);

        var headers = Rf64Headers.parse(b.array());
        Assertions.assertThat(headers.auxi()).isNull();
        Assertions.assertThat(headers.dataSize()).isEqualTo(DATA_SIZE);
    }

    @Test
    void missingDs64IsRejected() {
        var b = buffer(64);
        putPreamble(b);
        putFmt(b);
        putDataSentinel(b);

        Assertions.assertThatThrownBy(() -> Rf64Headers.parse(b.array()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("no ds64 chunk");
    }

    @Test
    void missingFmtIsRejected() {
        var b = buffer(64);
        putPreamble(b);
        putDs64(b);
        putDataSentinel(b);

        Assertions.assertThatThrownBy(() -> Rf64Headers.parse(b.array()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("No fmt chunk");
    }

    @Test
    void truncatedDs64IsRejected() {
        var b = buffer(64);
        putPreamble(b);
        putTag(b, "ds64");
        b.putInt(16); // below the mandatory 28 bytes
        b.put(new byte[16]);
        putDataSentinel(b);

        Assertions.assertThatThrownBy(() -> Rf64Headers.parse(b.array()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Invalid ds64 chunk");
    }

    @Test
    void riffFileIsRejected() {
        var header = minimalHeader();
        System.arraycopy("RIFF".getBytes(StandardCharsets.US_ASCII), 0, header, 0, 4);

        Assertions.assertThatThrownBy(() -> Rf64Headers.parse(header))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("expected chunk tag 'RF64', found 'RIFF'");
    }

    @Test
    void missingDataChunkIsRejected() {
        var b = buffer(12 + 36 + 24); // exactly preamble + ds64 + fmt, no data chunk
        putPreamble(b);
        putDs64(b);
        putFmt(b);

        Assertions.assertThatThrownBy(() -> Rf64Headers.parse(b.array()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("No data chunk found");
    }

    @Test
    void createReadsFileAndPrefixesErrorsWithTheFilename(@TempDir Path tmp) throws Exception {
        var file = tmp.resolve("rec.wav");
        Files.write(file, minimalHeader());
        Assertions.assertThat(Rf64Headers.create(file.toFile()).riffSize()).isEqualTo(RIFF_SIZE);

        var broken = minimalHeader();
        System.arraycopy("RIFF".getBytes(StandardCharsets.US_ASCII), 0, broken, 0, 4);
        var brokenFile = tmp.resolve("broken.wav");
        Files.write(brokenFile, broken);
        Assertions.assertThatThrownBy(() -> Rf64Headers.create(brokenFile.toFile()))
                .hasMessageContaining("broken.wav")
                .hasMessageContaining("expected chunk tag 'RF64'");
    }

    @Test
    void isRf64DetectsOnlyRf64Files(@TempDir Path tmp) throws Exception {
        var rf64 = tmp.resolve("rf64.wav");
        Files.write(rf64, minimalHeader());
        Assertions.assertThat(Rf64Headers.isRf64(rf64.toFile())).isTrue();

        var riff = tmp.resolve("riff.wav");
        var riffBytes = minimalHeader();
        System.arraycopy("RIFF".getBytes(StandardCharsets.US_ASCII), 0, riffBytes, 0, 4);
        Files.write(riff, riffBytes);
        Assertions.assertThat(Rf64Headers.isRf64(riff.toFile())).isFalse();

        var tooShort = tmp.resolve("short.wav");
        Files.write(tooShort, new byte[]{'R', 'F'});
        Assertions.assertThat(Rf64Headers.isRf64(tooShort.toFile())).isFalse();

        Assertions.assertThat(Rf64Headers.isRf64(tmp.resolve("missing.wav").toFile())).isFalse();
    }

    private static byte[] minimalHeader() {
        var b = buffer(128);
        putPreamble(b);
        putDs64(b);
        putFmt(b);
        putDataSentinel(b);
        return b.array();
    }

    private static ByteBuffer buffer(int size) {
        return ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN);
    }

    private static void putTag(ByteBuffer b, String tag) {
        b.put(tag.getBytes(StandardCharsets.ISO_8859_1));
    }

    private static void putPreamble(ByteBuffer b) {
        putTag(b, "RF64");
        b.putInt(0xFFFFFFFF);
        putTag(b, "WAVE");
    }

    /** Minimal ds64: 64-bit riff/data/sample sizes plus an empty chunk-size table. */
    private static void putDs64(ByteBuffer b) {
        putTag(b, "ds64");
        b.putInt(28);
        b.putLong(RIFF_SIZE);
        b.putLong(DATA_SIZE);
        b.putLong(SAMPLE_COUNT);
        b.putInt(0);
    }

    private static void putFmt(ByteBuffer b) {
        putTag(b, "fmt ");
        b.putInt(16);
        b.putShort((short) 1);
        b.putShort((short) 2);
        b.putInt(2_000_000);
        b.putInt(8_000_000);
        b.putShort((short) 4);
        b.putShort((short) 16);
    }

    private static void putDataSentinel(ByteBuffer b) {
        putTag(b, "data");
        b.putInt(0xFFFFFFFF);
    }
}