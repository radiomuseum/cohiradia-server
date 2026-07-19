package org.radiomuseum.cohiradia.server.transformer;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The repair criterion for dangling next-filename references: a chain break is only fixable when
 * the walked chain already covers every series file on disk (break at the end); leftover series
 * files mean a part in the middle is missing.
 */
class SDRUno2SDRUnoTest {

    private static final String PREFIX = "rec_SDRuno";

    @Test
    void chainCoveringAllSeriesFilesHasNoUnreachables(@TempDir Path tmp) throws IOException {
        var part1 = touch(tmp, "rec_SDRuno_20220611_210940Z_1125kHz_part1.wav");
        var part2 = touch(tmp, "rec_SDRuno_20220611_211140Z_1125kHz_part2.wav");
        touch(tmp, "other_SDRuno_20220611_210940Z_720kHz.wav"); // different series, must be ignored
        touch(tmp, "notes.txt");

        var unreachable = SDRUno2SDRUno.unreachableSeriesFiles(tmp.toFile(), PREFIX, List.of(part1, part2));

        assertThat(unreachable).isEmpty();
    }

    @Test
    void seriesFilesBeyondTheBreakAreReportedAsUnreachable(@TempDir Path tmp) throws IOException {
        var part1 = touch(tmp, "rec_SDRuno_20220611_210940Z_1125kHz_part1.wav");
        // part2 is missing on disk (the dangling reference), but part3/part4 exist:
        touch(tmp, "rec_SDRuno_20220611_211340Z_1125kHz_part3.wav");
        touch(tmp, "rec_SDRuno_20220611_211540Z_1125kHz_part4.wav");

        var unreachable = SDRUno2SDRUno.unreachableSeriesFiles(tmp.toFile(), PREFIX, List.of(part1));

        assertThat(unreachable).containsExactly(
                "rec_SDRuno_20220611_211340Z_1125kHz_part3.wav",
                "rec_SDRuno_20220611_211540Z_1125kHz_part4.wav");
    }

    private static File touch(Path dir, String name) throws IOException {
        var file = dir.resolve(name);
        Files.write(file, new byte[]{1});
        return file.toFile();
    }
}
