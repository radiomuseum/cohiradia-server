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
public class SeriesPointDto {

    /** Bucket label: day {@code yyyy-MM-dd}, ISO week {@code yyyy-Www} or month {@code yyyy-MM}. */
    @JsonProperty(value = "bucket")
    String bucket;

    @JsonProperty(value = "count")
    long count;

}
