package org.radiomuseum.cohiradia.meta.sdruno;

import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.radiomuseum.cohiradia.meta.utils.ByteUtils;

import java.nio.charset.StandardCharsets;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;

/**
 * The SDRuno header layout is parsed at fixed offsets — parsing must reject foreign wav layouts
 * (SDR Console rcvr chunk, extended fmt, SpectraVue 68-byte auxi) with a clear message instead of
 * returning garbage field values.
 */
class ChunkValidationTest {

    private static byte[] validHeader() {
        var start = ZonedDateTime.of(2023, 4, 14, 22, 50, 20, 0, ZoneOffset.UTC);
        return SdrUnoHeaders.createHeader(1000, 237000, 250000, "", start, start.plusMinutes(15));
    }

    @Test
    void validHeaderParses() {
        var header = validHeader();
        Assertions.assertThatCode(() -> parse(header)).doesNotThrowAnyException();
    }

    @Test
    void rcvrChunkInsteadOfAuxiIsRejectedWithTheFoundTag() {
        var header = validHeader();
        System.arraycopy("rcvr".getBytes(StandardCharsets.US_ASCII), 0, header, 36, 4);
        Assertions.assertThatThrownBy(() -> parse(header))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("expected chunk tag 'auxi', found 'rcvr'");
    }

    /** The most common foreign format gets a dedicated hint instead of the generic tag error. */
    @Test
    void rf64FileIsRejectedWithFormatHint() {
        var header = validHeader();
        System.arraycopy("RF64".getBytes(StandardCharsets.US_ASCII), 0, header, 0, 4);
        Assertions.assertThatThrownBy(() -> parse(header))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("RF64 wav")
                .hasMessageContaining("SDRconnect");
    }

    @Test
    void missingRiffOrWaveTagIsRejected() {
        var header = validHeader();
        header[0] = 'X';
        Assertions.assertThatThrownBy(() -> parse(header)).hasMessageContaining("expected chunk tag 'RIFF'");

        var header2 = validHeader();
        System.arraycopy("AVI ".getBytes(StandardCharsets.US_ASCII), 0, header2, 8, 4);
        Assertions.assertThatThrownBy(() -> parse(header2)).hasMessageContaining("expected chunk tag 'WAVE'");
    }

    @Test
    void extendedFmtChunkIsRejected() {
        var header = validHeader();
        System.arraycopy(ByteUtils.intToByte(18), 0, header, 16, 4); // fmt chunk size at offset 12+4
        Assertions.assertThatThrownBy(() -> parse(header)).hasMessageContaining("chunk size 18, expected 16");
    }

    @Test
    void foreignAuxiChunkSizeIsRejected() {
        var header = validHeader();
        System.arraycopy(ByteUtils.intToByte(68), 0, header, 40, 4); // auxi chunk size at offset 36+4
        Assertions.assertThatThrownBy(() -> parse(header)).hasMessageContaining("chunk size 68, expected 164");
    }

    @Test
    void wrongDataTagIsRejected() {
        var header = validHeader();
        System.arraycopy("LIST".getBytes(StandardCharsets.US_ASCII), 0, header, 208, 4);
        Assertions.assertThatThrownBy(() -> parse(header)).hasMessageContaining("expected chunk tag 'data', found 'LIST'");
    }

    @Test
    void nonPrintableTagBytesAreEscapedInTheMessage() {
        var header = validHeader();
        header[208] = (byte) 0xF1;
        header[209] = 0x00;
        Assertions.assertThatThrownBy(() -> parse(header)).hasMessageContaining("found '\\xf1\\x00");
    }

    private static void parse(byte[] header) {
        RiffHeader.create(java.util.Arrays.copyOfRange(header, 0, 12));
        FmtHeader.create(java.util.Arrays.copyOfRange(header, 12, 36));
        AuxiHeader.create(java.util.Arrays.copyOfRange(header, 36, 208));
        DataHeader.create(java.util.Arrays.copyOfRange(header, 208, 216));
    }
}
