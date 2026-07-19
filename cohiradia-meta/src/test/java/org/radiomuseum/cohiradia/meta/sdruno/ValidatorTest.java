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

/**
 * End-to-end regression test for the writer/validator chain: a file produced by
 * {@link SdrUnoHeaders#createHeader} together with matching YAML metadata must pass the
 * {@link Validator} without failures. Historically this failed three ways: the RIFF size missed the
 * 8-byte data chunk header, non-UTC recording dates shifted the auxi times by their offset, and
 * 128.2 kHz truncated to 128199 Hz.
 */
class ValidatorTest {

    private static final int PAYLOAD = 8000;                 // 2000 samples
    private static final int SAMPLE_RATE = 2_000_000;        // -> exactly 1 ms duration
    private static final ZonedDateTime START = ZonedDateTime.of(2021, 5, 1, 10, 0, 0, 0, ZoneId.of("+01:00"));

    @Test
    void selfCreatedFileWithMatchingMetadataHasNoFailures(@TempDir Path tmp) throws Exception {
        var wav = tmp.resolve("recording.wav");
        byte[] header = SdrUnoHeaders.createHeader(PAYLOAD, 128_200, SAMPLE_RATE, "",
                START, START.plusNanos(1_000_000));
        Files.write(wav, header);
        Files.write(wav, new byte[PAYLOAD], StandardOpenOption.APPEND);

        var yaml = tmp.resolve("recording.yaml");
        Files.writeString(yaml, """
                uri: recording.dat
                recording-date: 2021-05-01T10:00:00+01:00
                duration: 1
                band: MW
                frequency-unit: kHz
                frequency-low: 100.0
                frequency-high: 200.0
                encoding: int16
                center-frequency: 128.2
                bandwidth: 200.0
                """);

        var failures = new Validator().validate(wav.toFile(), yaml.toFile());

        Assertions.assertThat(failures).isEmpty();
    }

    @Test
    void headerOnlyChecksPassWithoutMetadata(@TempDir Path tmp) throws Exception {
        var wav = tmp.resolve("recording.wav");
        byte[] header = SdrUnoHeaders.createHeader(PAYLOAD, 128_200, SAMPLE_RATE, "",
                START, START.plusNanos(1_000_000));
        Files.write(wav, header);
        Files.write(wav, new byte[PAYLOAD], StandardOpenOption.APPEND);

        var failures = new Validator().validate(wav.toFile(), (File) null);

        Assertions.assertThat(failures).isEmpty();
    }
}
