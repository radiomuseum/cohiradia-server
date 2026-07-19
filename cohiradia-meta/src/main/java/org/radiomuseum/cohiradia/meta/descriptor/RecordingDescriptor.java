package org.radiomuseum.cohiradia.meta.descriptor;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.experimental.Accessors;

import java.text.NumberFormat;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

// No-arg + private all-args constructor (MetaData pattern): Jackson must be able to deserialize
// without the parameter-names module, which the CLI runtime does not ship.
@Builder
@Data
@NoArgsConstructor
@AllArgsConstructor(access = AccessLevel.PRIVATE)
@Accessors(fluent = true)
public class RecordingDescriptor {

    @JsonProperty(value = "id")
    private int id;
    @JsonProperty(value = "name")
    private String name;
    @JsonProperty(value = "center-frequency")
    private int centerFrequency;
    @JsonProperty(value = "sample-rate")
    private int sampleRate;
    @JsonProperty(value = "start-date")
    private ZonedDateTime startDate;
    @JsonProperty(value = "base-path")
    private String basePath;
    @JsonProperty(value = "parts")
    @Builder.Default
    private List<RecordingPartDescriptor> parts = new ArrayList<>();

    public String sizeAsGB() {
        var format = NumberFormat.getNumberInstance();
        format.setMaximumFractionDigits(2);
        return format.format(((double) parts().stream().map(RecordingPartDescriptor::size).reduce(Long::sum).orElse(0L) / 1024 / 1024 / 1024));
    }

    private static final DateTimeFormatter START_DATE_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm z");

    public String startDateFormatted() {
        return startDate == null ? "" : startDate.format(START_DATE_FORMAT);
    }

}
