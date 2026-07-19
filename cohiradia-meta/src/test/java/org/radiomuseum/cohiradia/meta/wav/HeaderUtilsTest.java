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
