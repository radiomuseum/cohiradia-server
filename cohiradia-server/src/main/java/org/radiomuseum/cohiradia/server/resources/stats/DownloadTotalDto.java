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
public class DownloadTotalDto {

    @JsonProperty(value = "id")
    int id;

    @JsonProperty(value = "name")
    String name;

    @JsonProperty(value = "total")
    long total;

}
