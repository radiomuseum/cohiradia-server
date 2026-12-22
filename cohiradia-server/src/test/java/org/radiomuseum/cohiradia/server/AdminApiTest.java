package org.radiomuseum.cohiradia.server;

import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.Test;

import static io.restassured.RestAssured.get;
import static io.restassured.RestAssured.given;
import static io.restassured.RestAssured.post;
import static org.hamcrest.Matchers.oneOf;
import static org.radiomuseum.cohiradia.server.TestDataResource.ADMIN_TOKEN;

/**
 * The operational endpoints live under /api/admin and are only usable with the correct
 * X-Admin-Token; the public metadata API stays read-only and token-free.
 */
@QuarkusTest
@QuarkusTestResource(TestDataResource.class)
class AdminApiTest {

    @Test
    void adminEndpointsRejectMissingOrWrongToken() {
        post("/api/admin/reload").then().statusCode(401);
        get("/api/admin/index-checksums").then().statusCode(401);
        given().header("X-Admin-Token", "wrong")
                .post("/api/admin/reload").then().statusCode(401);
    }

    @Test
    void adminEndpointsWorkWithTheConfiguredToken() {
        given().header("X-Admin-Token", ADMIN_TOKEN)
                .post("/api/admin/reload").then().statusCode(200);
        given().header("X-Admin-Token", ADMIN_TOKEN)
                .get("/api/admin/index-checksums").then().statusCode(200);
    }

    @Test
    void operationalEndpointsAreGoneFromTheMetadataApi() {
        // The old paths must not exist anymore (404 for unmatched, 405 when a path template
        // like /{id} matches but the method does not).
        asAdmin().post("/api/metadata/reload").then().statusCode(oneOf(404, 405));
        asAdmin().post("/api/metadata/import").then().statusCode(oneOf(404, 405));
        asAdmin().post("/api/metadata/index-checksums").then().statusCode(oneOf(404, 405));
    }

    private static io.restassured.specification.RequestSpecification asAdmin() {
        return given().cookie(SignedIn.COOKIE, SignedIn.session(1))
                .header("Origin", "https://cohiradia.radiomuseum.org");
    }

    @Test
    void publicMetadataApiStaysOpen() {
        get("/api/metadata").then().statusCode(200);
        get("/api/metadata/999").then().statusCode(404);
    }

    @Test
    void adminWavPatchRequiresTokenAndValidatesTheFile() {
        given().pathParam("name", "missing.wav")
                .patch("/api/admin/wav/nfn/{name}").then().statusCode(401);
        given().header("X-Admin-Token", ADMIN_TOKEN).pathParam("name", "missing.wav")
                .patch("/api/admin/wav/nfn/{name}").then().statusCode(404);
    }
}
