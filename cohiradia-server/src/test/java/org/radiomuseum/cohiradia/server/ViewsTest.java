package org.radiomuseum.cohiradia.server;

import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import static io.restassured.RestAssured.get;

/** The HTML views render and the compiled stylesheet is served from the proxied /view2 prefix. */
@QuarkusTest
@QuarkusTestResource(TestDataResource.class)
@ExtendWith(SignedIn.class)
class ViewsTest {

    @Test
    void statsDashboardRenders() {
        get("/view2/stats").then()
                .statusCode(200)
                .body(Matchers.containsString("chart-hero"))
                .body(Matchers.containsString("/view2/css/app.css"));
    }

    @Test
    void stylesheetIsServedBelowTheProxiedPrefix() {
        get("/view2/css/app.css").then()
                .statusCode(200)
                .contentType("text/css");
    }

    @Test
    void recordingsListRenders() {
        get("/view2/recordings/").then().statusCode(200);
    }

    /** The download rows show the indexed SHA-256 of each part so users can verify their files. */
    @Test
    void recordingDetailShowsPartChecksums() throws Exception {
        var expectedSha = org.radiomuseum.cohiradia.meta.utils.FileChecksums
                .compute(TestDataResource.part0).sha256();
        get("/view2/recordings/" + TestDataResource.RECORDING_ID).then()
                .statusCode(200)
                .body(Matchers.containsString("sha256: " + expectedSha));
    }
}
