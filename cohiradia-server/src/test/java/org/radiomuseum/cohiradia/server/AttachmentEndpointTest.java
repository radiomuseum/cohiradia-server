package org.radiomuseum.cohiradia.server;

import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.restassured.specification.RequestSpecification;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.radiomuseum.cohiradia.server.TestDataResource.RECORDING_ID;

/** Attachments are listed publicly, but only signed-in users get the files. */
@QuarkusTest
@QuarkusTestResource(TestDataResource.class)
class AttachmentEndpointTest {

    private static final String NAME = "Töne & 100% \"Radio\".mp3";
    private static final String LIST = "/api/metadata/" + RECORDING_ID + "/attachments";

    private Path directory;

    @BeforeEach
    void addAttachments() throws IOException {
        directory = Files.createDirectories(TestDataResource.part0.resolveSibling("attachments"));
        Files.writeString(directory.resolve(NAME), "0123456789");
        Files.writeString(directory.resolve(".DS_Store"), "x");
    }

    @AfterEach
    void removeAttachments() throws IOException {
        Files.delete(directory.resolve(NAME));
        Files.delete(directory.resolve(".DS_Store"));
        Files.delete(directory);
    }

    @Test
    void listedLinkDeliversTheFileToSignedInUsers() {
        var path = listedPath();
        signedIn().get(path).then().statusCode(200).body(equalTo("0123456789"))
                .header("Content-Length", "10").header("Content-Disposition", containsString("filename*=UTF-8''T%C3%B6ne%20"));
        signedIn().header("Range", "bytes=3-5").get(path).then().statusCode(206).body(equalTo("345"))
                .header("Content-Range", "bytes 3-5/10");
        signedIn().head(path).then().statusCode(200).header("Content-Length", "10");
    }

    @Test
    void detailPageShowsAttachmentsOnlyWhenThereAreSome() {
        signedIn().get("/view/recordings/" + RECORDING_ID).then().statusCode(200)
                .body(containsString("<h2>Attachments</h2>")).body(containsString("href=\"" + listedPath() + "\""))
                .body(containsString("T\u00f6ne &amp; 100% &quot;Radio&quot;.mp3")).body(containsString("1 KB"));
        signedIn().get("/view/recordings/" + TestDataResource.UNINDEXED_RECORDING_ID).then().statusCode(200)
                .body(not(containsString("Attachments")));
    }

    @Test
    void othersAreSentToTheLoginAndBack() {
        var path = listedPath();
        raw().get(path).then().statusCode(401);
        raw().head(path).then().statusCode(401);
        var login = raw().header("Accept", "text/html").redirects().follow(false).get(path).then()
                .statusCode(303).extract().header("Location");
        assertThat(login).startsWith("/view/login?next=%2Ffiles%2Fattachment%2F");
        // The login page accepts the file as target, otherwise the field would be empty.
        raw().get(login).then().statusCode(200).body(containsString("value=\"" + path + "\""));
    }

    @Test
    void unreadableFilesAreNotListed() {
        var file = directory.resolve(NAME).toFile();
        // Root may read everything, e.g. in the Docker build.
        assumeTrue(file.setReadable(false) && !file.canRead());
        given().get(LIST).then().statusCode(200).body("size()", equalTo(0));
        signedIn().get("/view/recordings/" + RECORDING_ID).then().body(not(containsString("Attachments")));
    }

    @Test
    void nothingOutsideTheDirectoryIsReachable() {
        for (var name : new String[]{"part0.wav", "..%2Fpart0.wav", "%2E%2E%2Fpart0.wav", "..", ".DS_Store", "missing"}) {
            assertThat(signedIn().get("/files/attachment/" + RECORDING_ID + "/" + name).statusCode())
                    .as(name).isBetween(400, 499);
        }
        signedIn().get("/files/attachment/999/x").then().statusCode(404);
    }

    private static String listedPath() {
        var url = given().get(LIST).then().statusCode(200).body("size()", equalTo(1))
                .body("[0].name", equalTo(NAME)).extract().jsonPath().getString("[0].url");
        assertThat(url).startsWith("https://archive.cohiradia.org/files/attachment/" + RECORDING_ID + "/");
        return URI.create(url).getRawPath();
    }

    private static RequestSpecification raw() {
        return given().urlEncodingEnabled(false);
    }

    private static RequestSpecification signedIn() {
        return raw().cookie(SignedIn.COOKIE, SignedIn.session(1));
    }
}
