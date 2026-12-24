package org.radiomuseum.cohiradia.server;

import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static io.restassured.RestAssured.get;
import static org.hamcrest.Matchers.equalTo;

/** The health check notices when the drive with the recordings is gone. */
@QuarkusTest
@QuarkusTestResource(TestDataResource.class)
class HealthEndpointTest {

    @Test
    void reportsMissingRecordings() throws Exception {
        get("/api/health").then().statusCode(200).header("Cache-Control", "no-store")
                .body(equalTo("{\"status\":\"UP\",\"database\":true,\"recordings\":true}"));
        var data = TestDataResource.part0.getParent();
        var data200 = TestDataResource.unindexedDataDir;
        Files.move(data, away(data));
        Files.move(data200, away(data200));
        try {
            get("/api/health").then().statusCode(503)
                    .body(equalTo("{\"status\":\"DOWN\",\"database\":true,\"recordings\":false}"));
        } finally {
            Files.move(away(data), data);
            Files.move(away(data200), data200);
        }
        get("/api/health").then().statusCode(200);
    }

    private static Path away(Path directory) {
        return directory.resolveSibling(directory.getFileName() + "-away");
    }
}
