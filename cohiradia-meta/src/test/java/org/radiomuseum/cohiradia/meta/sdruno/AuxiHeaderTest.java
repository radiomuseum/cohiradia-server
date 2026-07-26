package org.radiomuseum.cohiradia.meta.sdruno;

import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.ZoneId;
import java.time.ZonedDateTime;

class AuxiHeaderTest {

    @Test
    @DisplayName("Timestamp Test")
    public void t1() {
        var time = ZonedDateTime.of(2022, 11, 23, 20, 11, 45, 0, ZoneId.of("UTC"));
        var input = AuxiHeader.builder()
                .startTime(time)
                .stopTime(time)
                .build();

        var actual = AuxiHeader.create(input.toByteArray());
        Assertions.assertThat(actual.startTime().getYear()).isEqualTo(2022);
        Assertions.assertThat(actual.startTime().getMonthValue()).isEqualTo(11);
        Assertions.assertThat(actual.startTime().getDayOfMonth()).isEqualTo(23);
        Assertions.assertThat(actual.startTime().getNano()).isEqualTo(0);
    }

    /** Bytes after the NUL terminator of nextfilename (leftover recorder buffer) must be ignored. */
    @Test
    void nextFilenameStopsAtNulTerminator() {
        var name = "recording_2.wav";
        var bytes = AuxiHeader.builder()
                .startTime(ZonedDateTime.of(2022, 11, 23, 20, 11, 45, 0, ZoneId.of("UTC")))
                .stopTime(ZonedDateTime.of(2022, 11, 23, 21, 0, 0, 0, ZoneId.of("UTC")))
                .nextfilename(name)
                .build().toByteArray();
        var garbage = "old_longer_recording_name.wav".getBytes();
        System.arraycopy(garbage, 0, bytes, 76 + name.length() + 1, garbage.length);

        Assertions.assertThat(AuxiHeader.create(bytes).nextfilename()).isEqualTo(name);
    }

    /** Real archive files exist with zeroed SYSTEMTIME (day 0) — parsing must not throw. */
    @Test
    void corruptTimesParseAsNullInsteadOfThrowing() {
        var valid = AuxiHeader.builder()
                .startTime(ZonedDateTime.of(2022, 11, 23, 20, 11, 45, 0, ZoneId.of("UTC")))
                .stopTime(ZonedDateTime.of(2022, 11, 23, 21, 0, 0, 0, ZoneId.of("UTC")))
                .build().toByteArray();
        var zeroedTimes = valid.clone();
        java.util.Arrays.fill(zeroedTimes, 8, 40, (byte) 0); // start + stop SYSTEMTIME

        var actual = AuxiHeader.create(zeroedTimes);
        Assertions.assertThat(actual.startTime()).isNull();
        Assertions.assertThat(actual.stopTime()).isNull();
        // and null times serialize back as zeroed SYSTEMTIME, byte-identical
        Assertions.assertThat(actual.toByteArray()).isEqualTo(zeroedTimes);
    }

}