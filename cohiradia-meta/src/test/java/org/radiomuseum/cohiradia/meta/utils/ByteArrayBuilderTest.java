package org.radiomuseum.cohiradia.meta.utils;

import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;

import java.time.ZoneOffset;
import java.time.ZonedDateTime;

class ByteArrayBuilderTest {

    @Test
    void t1() {
        var actual = ByteArrayBuilder.create(4).append("ue", 4).toByteArray();
        var expected = new byte[]{'u', 'e', '\0', '\0'};
        Assertions.assertThat(actual).isEqualTo(expected);
    }

    @Test
    void t2() {
        var actual = ByteArrayBuilder.create(4).append(null, 4).toByteArray();
        var expected = new byte[]{'\0', '\0', '\0', '\0'};
        Assertions.assertThat(actual).isEqualTo(expected);
    }

    @Test
    void overlongStringIsRejectedInsteadOfCorruptingTheBuffer() {
        var builder = ByteArrayBuilder.create(4);
        Assertions.assertThatThrownBy(() -> builder.append("toolong", 4))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void dwordOverflowIsRejectedInsteadOfSilentlyTruncating() {
        var builder = ByteArrayBuilder.create(4);
        Assertions.assertThatThrownBy(() -> builder.append(0x1_0000_0000L))
                .isInstanceOf(IllegalArgumentException.class);
        Assertions.assertThatThrownBy(() -> builder.append(-1L))
                .isInstanceOf(IllegalArgumentException.class);
    }

    /** SYSTEMTIME counts Sunday as 0 (Java: 7); the day-of-week short sits at offset 4. */
    @Test
    void sundayIsWrittenAsSystemtimeZero() {
        var sunday = ZonedDateTime.of(2022, 11, 20, 12, 0, 0, 0, ZoneOffset.UTC);
        var bytes = ByteArrayBuilder.create(16).append(sunday).toByteArray();
        Assertions.assertThat(bytes[4]).isEqualTo((byte) 0);
    }

    /** The auxi chunk stores UTC: wall-clock fields of a +01:00 input must be shifted. */
    @Test
    void timestampsAreNormalizedToUtcBeforeWriting() {
        var local = ZonedDateTime.of(2021, 1, 1, 10, 0, 0, 0, ZoneOffset.ofHours(1));
        var bytes = ByteArrayBuilder.create(16).append(local).toByteArray();
        Assertions.assertThat(bytes[8]).isEqualTo((byte) 9); // hour field: 10:00+01:00 == 09:00Z
    }
}