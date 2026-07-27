package org.radiomuseum.cohiradia.meta.sdruno;

import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZoneId;
import java.time.ZonedDateTime;

/**
 * Test headers are built synthetically. RF64: RF64/WAVE preamble, minimal ds64 chunk (28 bytes),
 * 16-byte fmt chunk and a data chunk carrying the 0xFFFFFFFF size sentinel — the layout
 * SDRconnect writes for recordings > 4 GB. RIFF: plain preamble with foreign chunks (SDR Console
 * 'rcvr', extended fmt).
 */
class ForeignWavHeadersTest {

    private static final long RIFF_SIZE = 5_000_000_100L;
    private static final long DATA_SIZE = 5_000_000_000L;
    private static final long SAMPLE_COUNT = 1_250_000_000L;

    @Test
    void minimalRf64HeaderParses() {
        var headers = ForeignWavHeaders.parse(minimalRf64Header());

        Assertions.assertThat(headers.format()).isEqualTo("RF64");
        Assertions.assertThat(headers.isRf64()).isTrue();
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

    /** The SDR Console layout: plain RIFF, a foreign 'rcvr' chunk instead of 'auxi'. */
    @Test
    void riffWithRcvrChunkParses() {
        var b = buffer(160);
        putRiffPreamble(b, 1_000_000);
        putFmt(b);
        putTag(b, "rcvr");
        b.putInt(16);
        b.put(new byte[16]);
        putTag(b, "data");
        b.putInt(999_000);

        var headers = ForeignWavHeaders.parse(b.array());
        Assertions.assertThat(headers.format()).isEqualTo("RIFF");
        Assertions.assertThat(headers.isRf64()).isFalse();
        Assertions.assertThat(headers.riffSize()).isEqualTo(1_000_000);
        Assertions.assertThat(headers.dataSize()).isEqualTo(999_000);
        Assertions.assertThat(headers.auxi()).isNull();
        // 12 preamble + 24 fmt + 24 rcvr + 8 data chunk header
        Assertions.assertThat(headers.dataOffset()).isEqualTo(68);
    }

    /** Extended fmt (18 bytes, WAVE_FORMAT_EXTENSIBLE tag) is tolerated — read-only parser. */
    @Test
    void extendedFmtChunkIsAccepted() {
        var b = buffer(96);
        putRiffPreamble(b, 1_000_000);
        putTag(b, "fmt ");
        b.putInt(18);
        b.putShort((short) 0xFFFE);
        b.putShort((short) 2);
        b.putInt(2_000_000);
        b.putInt(8_000_000);
        b.putShort((short) 4);
        b.putShort((short) 16);
        b.putShort((short) 0); // cbSize
        putTag(b, "data");
        b.putInt(1000);

        var headers = ForeignWavHeaders.parse(b.array());
        Assertions.assertThat(headers.fmt().chunkSize()).isEqualTo(18);
        Assertions.assertThat(headers.fmt().formatTag()).isEqualTo((short) 0xFFFE);
        Assertions.assertThat(headers.fmt().nBitsPerSample()).isEqualTo((short) 16);
    }

    /** A zero data size (recorder crashed mid-write) is kept raw — the caller falls back to the file length. */
    @Test
    void riffZeroDataSizeIsKeptRaw() {
        var b = buffer(64);
        putRiffPreamble(b, 0);
        putFmt(b);
        putTag(b, "data");
        b.putInt(0);

        Assertions.assertThat(ForeignWavHeaders.parse(b.array()).dataSize()).isZero();
    }

    /** Files < 4 GB may carry a real 32-bit data size instead of the sentinel. */
    @Test
    void real32BitDataSizeWinsOverDs64() {
        var b = buffer(128);
        putRf64Preamble(b);
        putDs64(b);
        putFmt(b);
        putTag(b, "data");
        b.putInt(1234);

        Assertions.assertThat(ForeignWavHeaders.parse(b.array()).dataSize()).isEqualTo(1234);
    }

    /** Chunk order is not fixed and unknown chunks (bext, JUNK, ...) must be skipped word-aligned. */
    @Test
    void unknownOddSizedChunkIsSkippedWithPadding() {
        var b = buffer(160);
        putRf64Preamble(b);
        putTag(b, "JUNK");
        b.putInt(3); // odd size: consumes 3 payload bytes + 1 pad byte
        b.put(new byte[4]);
        putDs64(b);
        putFmt(b);
        putDataSentinel(b);

        var headers = ForeignWavHeaders.parse(b.array());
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
        putRf64Preamble(b);
        putDs64(b);
        putFmt(b);
        b.put(auxi.toByteArray());
        putDataSentinel(b);

        var headers = ForeignWavHeaders.parse(b.array());
        Assertions.assertThat(headers.auxi()).isNotNull();
        Assertions.assertThat(headers.auxi().centerFreq()).isEqualTo(720_000);
        Assertions.assertThat(headers.auxi().startTime()).isEqualTo(start);
    }

    /** Foreign auxi variants (e.g. the 68-byte SpectraVue layout) are skipped, not fatal. */
    @Test
    void foreignAuxiVariantIsSkipped() {
        var b = buffer(192);
        putRf64Preamble(b);
        putDs64(b);
        putFmt(b);
        putTag(b, "auxi");
        b.putInt(68);
        b.put(new byte[68]);
        putDataSentinel(b);

        var headers = ForeignWavHeaders.parse(b.array());
        Assertions.assertThat(headers.auxi()).isNull();
        Assertions.assertThat(headers.dataSize()).isEqualTo(DATA_SIZE);
    }

    @Test
    void rf64WithoutDs64IsRejected() {
        var b = buffer(64);
        putRf64Preamble(b);
        putFmt(b);
        putDataSentinel(b);

        Assertions.assertThatThrownBy(() -> ForeignWavHeaders.parse(b.array()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("no ds64 chunk");
    }

    @Test
    void missingFmtIsRejected() {
        var b = buffer(64);
        putRf64Preamble(b);
        putDs64(b);
        putDataSentinel(b);

        Assertions.assertThatThrownBy(() -> ForeignWavHeaders.parse(b.array()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("No fmt chunk");
    }

    @Test
    void truncatedDs64IsRejected() {
        var b = buffer(64);
        putRf64Preamble(b);
        putTag(b, "ds64");
        b.putInt(16); // below the mandatory 28 bytes
        b.put(new byte[16]);
        putDataSentinel(b);

        Assertions.assertThatThrownBy(() -> ForeignWavHeaders.parse(b.array()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Invalid ds64 chunk");
    }

    @Test
    void nonWavFileIsRejected() {
        var header = minimalRf64Header();
        System.arraycopy("AVI ".getBytes(StandardCharsets.US_ASCII), 0, header, 0, 4);

        Assertions.assertThatThrownBy(() -> ForeignWavHeaders.parse(header))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("expected chunk tag 'RIFF' or 'RF64', found 'AVI '");
    }

    @Test
    void missingDataChunkIsRejected() {
        var b = buffer(12 + 36 + 24); // exactly preamble + ds64 + fmt, no data chunk
        putRf64Preamble(b);
        putDs64(b);
        putFmt(b);

        Assertions.assertThatThrownBy(() -> ForeignWavHeaders.parse(b.array()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("No data chunk found");
    }

    @Test
    void createReadsFileAndPrefixesErrorsWithTheFilename(@TempDir Path tmp) throws Exception {
        var file = tmp.resolve("rec.wav");
        Files.write(file, minimalRf64Header());
        Assertions.assertThat(ForeignWavHeaders.create(file.toFile()).riffSize()).isEqualTo(RIFF_SIZE);

        var broken = minimalRf64Header();
        System.arraycopy("AVI ".getBytes(StandardCharsets.US_ASCII), 0, broken, 0, 4);
        var brokenFile = tmp.resolve("broken.wav");
        Files.write(brokenFile, broken);
        Assertions.assertThatThrownBy(() -> ForeignWavHeaders.create(brokenFile.toFile()))
                .hasMessageContaining("broken.wav")
                .hasMessageContaining("expected chunk tag 'RIFF' or 'RF64'");
    }

    @Test
    void isRf64DetectsOnlyRf64Files(@TempDir Path tmp) throws Exception {
        var rf64 = tmp.resolve("rf64.wav");
        Files.write(rf64, minimalRf64Header());
        Assertions.assertThat(ForeignWavHeaders.isRf64(rf64.toFile())).isTrue();

        var riff = tmp.resolve("riff.wav");
        var riffBytes = minimalRf64Header();
        System.arraycopy("RIFF".getBytes(StandardCharsets.US_ASCII), 0, riffBytes, 0, 4);
        Files.write(riff, riffBytes);
        Assertions.assertThat(ForeignWavHeaders.isRf64(riff.toFile())).isFalse();

        var tooShort = tmp.resolve("short.wav");
        Files.write(tooShort, new byte[]{'R', 'F'});
        Assertions.assertThat(ForeignWavHeaders.isRf64(tooShort.toFile())).isFalse();

        Assertions.assertThat(ForeignWavHeaders.isRf64(tmp.resolve("missing.wav").toFile())).isFalse();
    }

    private static byte[] minimalRf64Header() {
        var b = buffer(128);
        putRf64Preamble(b);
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

    private static void putRf64Preamble(ByteBuffer b) {
        putTag(b, "RF64");
        b.putInt(0xFFFFFFFF);
        putTag(b, "WAVE");
    }

    private static void putRiffPreamble(ByteBuffer b, int riffSize) {
        putTag(b, "RIFF");
        b.putInt(riffSize);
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
