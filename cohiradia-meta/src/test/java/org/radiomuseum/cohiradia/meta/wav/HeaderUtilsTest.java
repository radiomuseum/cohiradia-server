package org.radiomuseum.cohiradia.meta.wav;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.radiomuseum.cohiradia.meta.sdruno.SdrUnoHeaders;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.ZoneId;
import java.time.ZonedDateTime;

import static org.assertj.core.api.Assertions.assertThat;

class HeaderUtilsTest {

    /** patchAuxiTimes must rewrite exactly the 32 time bytes; a corrupt header becomes parseable. */
    @Test
    void patchAuxiTimesIsSurgical(@TempDir Path tmp) throws Exception {
        var start = ZonedDateTime.of(2023, 4, 14, 22, 50, 20, 0, ZoneId.of("UTC"));
        byte[] header = SdrUnoHeaders.createHeader(500, 237_000, 2_000_000, "", start, start.plusMinutes(15));
        java.util.Arrays.fill(header, HeaderUtils.AUXI_TIMES_OFFSET,
                HeaderUtils.AUXI_TIMES_OFFSET + HeaderUtils.AUXI_TIMES_LENGTH, (byte) 0); // corrupt the times
        var file = tmp.resolve("broken.wav");
        Files.write(file, header);
        Files.write(file, new byte[500], StandardOpenOption.APPEND);
        assertThat(SdrUnoHeaders.create(file.toFile()).auxi().startTime()).isNull();
        byte[] before = Files.readAllBytes(file);

        HeaderUtils.patchAuxiTimes(file.toFile(), start, start.plusMinutes(15));

        byte[] after = Files.readAllBytes(file);
        var parsed = SdrUnoHeaders.create(file.toFile());
        assertThat(parsed.auxi().startTime().toInstant()).isEqualTo(start.toInstant());
        assertThat(parsed.auxi().stopTime().toInstant()).isEqualTo(start.plusMinutes(15).toInstant());
        for (int i = 0; i < after.length; i++) {
            if (i < HeaderUtils.AUXI_TIMES_OFFSET || i >= HeaderUtils.AUXI_TIMES_OFFSET + HeaderUtils.AUXI_TIMES_LENGTH) {
                assertThat(after[i]).as("byte %d outside the time fields", i).isEqualTo(before[i]);
            }
        }
    }

    /** clearNextFilename must zero exactly the 96-byte field and leave every other byte alone. */
    @Test
    void clearNextFilenameIsSurgical(@TempDir Path tmp) throws Exception {
        var start = ZonedDateTime.of(2022, 6, 11, 21, 9, 40, 0, ZoneId.of("UTC"));
        byte[] header = SdrUnoHeaders.createHeader(500, 1_000_000, 2_000_000,
                "rec_SDRuno_20220611_211140Z_1125kHz_part2.wav", start, start.plusMinutes(2));
        var file = tmp.resolve("part1.wav");
        Files.write(file, header);
        Files.write(file, new byte[500], StandardOpenOption.APPEND);
        byte[] before = Files.readAllBytes(file);

        HeaderUtils.clearNextFilename(file.toFile());

        byte[] after = Files.readAllBytes(file);
        assertThat(SdrUnoHeaders.create(file.toFile()).auxi().nextfilename()).isEmpty();
        for (int i = 0; i < after.length; i++) {
            if (i >= HeaderUtils.NEXT_FILENAME_OFFSET
                    && i < HeaderUtils.NEXT_FILENAME_OFFSET + HeaderUtils.NEXT_FILENAME_LENGTH) {
                assertThat(after[i]).as("byte %d inside the field", i).isEqualTo((byte) 0);
            } else {
                assertThat(after[i]).as("byte %d outside the field", i).isEqualTo(before[i]);
            }
        }
    }
}
