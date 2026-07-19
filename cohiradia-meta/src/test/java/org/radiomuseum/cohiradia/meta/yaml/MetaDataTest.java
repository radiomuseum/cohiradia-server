package org.radiomuseum.cohiradia.meta.yaml;

import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;

class MetaDataTest {

    /** 1000 * 128.2 is 128199.99… in double math — plain truncation used to yield 128199 Hz. */
    @Test
    void centerFrequencyRoundsInsteadOfTruncating() {
        var metaData = MetaData.builder().frequencyUnit("kHz").centerFrequency(128.2).build();
        Assertions.assertThat(metaData.centerFrequencyAsHz()).isEqualTo(128_200);
    }

    @Test
    void centerFrequencySupportsAllUnits() {
        Assertions.assertThat(MetaData.builder().frequencyUnit("Hz").centerFrequency(500).build()
                .centerFrequencyAsHz()).isEqualTo(500);
        Assertions.assertThat(MetaData.builder().frequencyUnit("kHz").centerFrequency(1602).build()
                .centerFrequencyAsHz()).isEqualTo(1_602_000);
        Assertions.assertThat(MetaData.builder().frequencyUnit("MHz").centerFrequency(1.485).build()
                .centerFrequencyAsHz()).isEqualTo(1_485_000);
    }
}
