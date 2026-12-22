package org.radiomuseum.cohiradia.server;

import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import lombok.SneakyThrows;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.radiomuseum.cohiradia.meta.utils.FileChecksums;
import org.w3c.dom.Document;
import org.w3c.dom.Element;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

import static io.restassured.RestAssured.get;
import static org.assertj.core.api.Assertions.assertThat;
import static org.radiomuseum.cohiradia.server.TestDataResource.PART_SIZE;
import static org.radiomuseum.cohiradia.server.TestDataResource.RECORDING_ID;

/**
 * The metalink endpoint must produce a well-formed RFC 5854 document with one file entry per wav
 * part: exact size, the indexed SHA-256 and an absolute URL onto the resumable wav endpoint.
 */
@QuarkusTest
@QuarkusTestResource(TestDataResource.class)
@ExtendWith(SignedIn.class)
class MetalinkEndpointTest {

    @Test
    @SneakyThrows
    void metalinkListsEveryPartWithSizeHashAndUrl() {
        var response = get("/files/metalink/" + RECORDING_ID).then()
                .statusCode(200)
                .header("Content-Type", org.hamcrest.Matchers.startsWith("application/metalink4+xml"))
                .header("Content-Disposition", "attachment; filename=\"testrec.meta4\"")
                .extract();

        Document document = DocumentBuilderFactory.newDefaultInstance().newDocumentBuilder()
                .parse(new ByteArrayInputStream(response.asString().getBytes(StandardCharsets.UTF_8)));
        assertThat(document.getDocumentElement().getTagName()).isEqualTo("metalink");
        assertThat(document.getDocumentElement().getNamespaceURI()).isNull(); // non-namespace-aware parse

        var files = document.getElementsByTagName("file");
        assertThat(files.getLength()).isEqualTo(2);

        for (int i = 0; i < files.getLength(); i++) {
            var file = (Element) files.item(i);
            assertThat(file.getAttribute("name")).isEqualTo("part" + i + ".wav");
            assertThat(file.getElementsByTagName("size").item(0).getTextContent())
                    .isEqualTo(String.valueOf(PART_SIZE));
            var expectedSha = FileChecksums.compute(i == 0 ? TestDataResource.part0 : TestDataResource.part1).sha256();
            assertThat(file.getElementsByTagName("hash").item(0).getTextContent()).isEqualTo(expectedSha);
            assertThat(((Element) file.getElementsByTagName("hash").item(0)).getAttribute("type"))
                    .isEqualTo("sha-256");
            assertThat(file.getElementsByTagName("url").item(0).getTextContent())
                    .startsWith("https://cohiradia.radiomuseum.org/files/wav/" + RECORDING_ID + "?part=" + i + "&u=1&exp=")
                    .contains("&sig=");
        }
    }

    @Test
    void unknownRecordingIs404() {
        get("/files/metalink/999").then().statusCode(404);
    }
}
