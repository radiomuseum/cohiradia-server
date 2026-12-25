package org.radiomuseum.cohiradia.server;

import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Map;

import static io.restassured.RestAssured.get;
import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.radiomuseum.cohiradia.server.TestDataResource.ADMIN_TOKEN;
import static org.radiomuseum.cohiradia.server.TestDataResource.RECORDING_ID;

/**
 * The torrent endpoint serves the indexer-generated metainfo file and the web seed endpoint
 * delivers the exact bytes BitTorrent clients will verify against the piece hashes.
 */
@QuarkusTest
@QuarkusTestResource(TestDataResource.class)
@ExtendWith(SignedIn.class)
@TestProfile(TorrentEndpointTest.TorrentEnabled.class)
class TorrentEndpointTest {

    /** Torrents are off by default, see AccessControlTest. The trailing slash must not end up in any URL. */
    public static class TorrentEnabled implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            return Map.of("rmorg.torrent.enabled", "true",
                    "rmorg.public.base-url", "https://archive.cohiradia.org/");
        }
    }

    @Test
    void indexerGeneratesTorrentAndWebSeedServesTheBytes() throws Exception {
        // The torrent is created by the indexer run; before that: 404 with a hint.
        var torrentUrl = "/files/torrent/" + RECORDING_ID;
        if (get(torrentUrl).statusCode() == 404) {
            given().header("X-Admin-Token", ADMIN_TOKEN)
                    .post("/api/admin/index-checksums").then().statusCode(202);
            for (int i = 0; i < 100 && statusBody().contains("\"running\":true"); i++) {
                Thread.sleep(100);
            }
        }

        var torrent = get(torrentUrl).then()
                .statusCode(200)
                .header("Content-Type", org.hamcrest.Matchers.startsWith("application/x-bittorrent"))
                .header("Content-Disposition", "attachment; filename=\"testrec.torrent\"")
                .extract().asByteArray();

        var body = new String(torrent, StandardCharsets.ISO_8859_1);
        assertThat(body).startsWith("d");
        assertThat(body).contains("4:infod");
        assertThat(body).contains("8:url-listl");
        assertThat(body).contains("https://archive.cohiradia.org/files/ws/" + RECORDING_ID + "/");
        assertThat(body).contains("4:name7:TESTREC");
        assertThat(body).contains("9:part0.wav").contains("9:part1.wav");

        // Web seed: the URL a client derives (url-list + name/file) must serve the exact bytes.
        var wsUrl = "/files/ws/" + RECORDING_ID + "/TESTREC/part0.wav";
        var full = get(wsUrl).then().statusCode(200).extract().asByteArray();
        assertThat(full).isEqualTo(Files.readAllBytes(TestDataResource.part0));

        var slice = given().header("Range", "bytes=100-299").get(wsUrl);
        assertThat(slice.statusCode()).isEqualTo(206);
        assertThat(slice.asByteArray()).isEqualTo(Arrays.copyOfRange(full, 100, 300));

        get("/files/ws/" + RECORDING_ID + "/WRONGDIR/part0.wav").then().statusCode(404);
        get("/files/ws/" + RECORDING_ID + "/TESTREC/nope.wav").then().statusCode(404);
    }

    @Test
    void metalinkIgnoresTrailingSlashOfTheBaseUrl() {
        assertThat(get("/files/metalink/" + RECORDING_ID).then().statusCode(200).extract().asString())
                .contains("https://archive.cohiradia.org/files/wav/" + RECORDING_ID)
                .doesNotContain("cohiradia.org//");
    }

    private static String statusBody() {
        return given().header("X-Admin-Token", ADMIN_TOKEN)
                .get("/api/admin/index-checksums").asString();
    }
}
