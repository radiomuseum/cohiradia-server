package org.radiomuseum.cohiradia.server;

import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.security.MessageDigest;
import java.util.HexFormat;

import static io.restassured.RestAssured.get;

/** The HTML views render and the compiled stylesheet is served from the proxied /view prefix. */
@QuarkusTest
@QuarkusTestResource(TestDataResource.class)
@ExtendWith(SignedIn.class)
class ViewsTest {

    @Test
    void statsDashboardRenders() {
        get("/view/stats").then()
                .statusCode(200)
                .body(Matchers.containsString("chart-hero"))
                .body(Matchers.containsString("/view/css/app.css"));
    }

    @Test
    void stylesheetIsServedBelowTheProxiedPrefix() {
        get("/view/css/app.css").then()
                .statusCode(200)
                .contentType("text/css");
    }

    @Test
    void recordingsListRenders() {
        get("/view/recordings/").then().statusCode(200);
    }

    /** The download rows show the indexed SHA-256 of each part so users can verify their files. */
    @Test
    void recordingDetailShowsPartChecksums() throws Exception {
        var expectedSha = org.radiomuseum.cohiradia.meta.utils.FileChecksums
                .compute(TestDataResource.part0).sha256();
        get("/view/recordings/" + TestDataResource.RECORDING_ID).then()
                .statusCode(200)
                .body(Matchers.containsString("sha256: " + expectedSha));
    }

    @Test
    void recordingsListShowsTitleAndFallsBackToTheName() {
        get("/view/recordings/").then().statusCode(200)
                .body(Matchers.containsString("Test Recording 100"))
                .body(Matchers.containsString("2025-05-01 10:00"))
                .body(Matchers.containsString("1000 kHz"))
                .body(Matchers.containsString("2000 kS/s"))
                .body(Matchers.containsString("UNINDEXED"));
    }

    @Test
    void recordingWithoutMetadataRendersAndUnknownIs404() {
        get("/view/recordings/" + TestDataResource.UNINDEXED_RECORDING_ID).then().statusCode(200)
                .body(Matchers.containsString("<h1>UNINDEXED</h1>"))
                .body(Matchers.containsString("/files/wav/200?part=0"));
        get("/view/recordings/999").then().statusCode(404);
    }

    @Test
    void stylesheetUrlChangesWithItsContent() throws Exception {
        var css = get("/view/css/app.css").then().statusCode(200).extract().asByteArray();
        var hash = HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(css), 0, 6);
        var link = "/view/css/app.css?v=" + hash;
        get("/view/login").then().body(Matchers.containsString("href=\"" + link + "\""));
        get(link).then().statusCode(200);
    }
}
