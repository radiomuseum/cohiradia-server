package org.radiomuseum.cohiradia.server.resources.stats;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.xml.bind.annotation.XmlRootElement;
import lombok.Builder;
import lombok.Data;
import lombok.experimental.Accessors;

@Builder
@Data
@Accessors(fluent = true)
@XmlRootElement
public class OverviewDto {

    @JsonProperty(value = "totalDownloads")
    long totalDownloads;

    @JsonProperty(value = "distinctRecordings")
    long distinctRecordings;

    @JsonProperty(value = "totalBytes")
    long totalBytes;

    @JsonProperty(value = "firstEvent")
    String firstEvent;

    @JsonProperty(value = "lastEvent")
    String lastEvent;

}
