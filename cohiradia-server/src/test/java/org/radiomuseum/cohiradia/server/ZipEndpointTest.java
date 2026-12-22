package org.radiomuseum.cohiradia.server;

import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.restassured.response.Response;
import lombok.SneakyThrows;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.zip.ZipInputStream;

import static io.restassured.RestAssured.get;
import static io.restassured.RestAssured.given;
import static io.restassured.RestAssured.head;
import static io.restassured.RestAssured.post;
import static org.assertj.core.api.Assertions.assertThat;
import static org.radiomuseum.cohiradia.server.TestDataResource.RECORDING_ID;
import static org.radiomuseum.cohiradia.server.TestDataResource.UNINDEXED_RECORDING_ID;

/**
 * End-to-end tests for the resumable virtual-zip download: exact headers, tool-readable archive,
 * byte-exact ranges against the full stream, strong-ETag If-Range semantics and the async checksum
 * indexer that unlocks the endpoint for unindexed recordings.
 */
@QuarkusTest
@QuarkusTestResource(TestDataResource.class)
@ExtendWith(SignedIn.class)
class ZipEndpointTest {

    private static final String ZIP = "/files/zip/" + RECORDING_ID;

    @Test
    void headIsExactAndResumable() {
        var response = head(ZIP).then()
                .statusCode(200)
                .header("Accept-Ranges", "bytes")
                .header("Content-Type", "application/zip")
                .header("Content-Disposition", "attachment; filename=\"testrec.zip\"")
                .extract();
        assertThat(response.header("ETag")).startsWith("\"z1-").endsWith("\"");
        assertThat(Long.parseLong(response.header("Content-Length")))
                .isEqualTo(get(ZIP).asByteArray().length);
    }

    @Test
    @SneakyThrows
    void fullDownloadIsAValidArchiveWithChecksumEntry() {
        var body = get(ZIP).then().statusCode(200).extract().asByteArray();
        try (var zip = new ZipInputStream(new ByteArrayInputStream(body))) {
            var sums = zip.getNextEntry();
            assertThat(sums.getName()).isEqualTo("TESTREC/SHA256SUMS.txt");
            var lines = new String(zip.readAllBytes(), StandardCharsets.UTF_8);
            assertThat(lines).contains("  part0.wav\n").contains("  part1.wav\n");

            assertThat(zip.getNextEntry().getName()).isEqualTo("TESTREC/part0.wav");
            assertThat(zip.readAllBytes()).isEqualTo(Files.readAllBytes(TestDataResource.part0));
            assertThat(zip.getNextEntry().getName()).isEqualTo("TESTREC/part1.wav");
            assertThat(zip.readAllBytes()).isEqualTo(Files.readAllBytes(TestDataResource.part1));
            assertThat(zip.getNextEntry()).isNull();
        }
    }

    @Test
    void rangesAreByteExactSlicesOfTheFullStream() {
        var full = get(ZIP).asByteArray();

        var mid = range("bytes=100-299");
        assertThat(mid.statusCode()).isEqualTo(206);
        assertThat(mid.header("Content-Range")).isEqualTo("bytes 100-299/" + full.length);
        assertThat(mid.asByteArray()).isEqualTo(Arrays.copyOfRange(full, 100, 300));

        var suffix = range("bytes=-75");
        assertThat(suffix.statusCode()).isEqualTo(206);
        assertThat(suffix.asByteArray()).isEqualTo(Arrays.copyOfRange(full, full.length - 75, full.length));

        // Open-ended resume across the part boundary into the central directory tail.
        var tail = range("bytes=" + (full.length - 500) + "-");
        assertThat(tail.asByteArray()).isEqualTo(Arrays.copyOfRange(full, full.length - 500, full.length));

        assertThat(range("bytes=999999999-").statusCode()).isEqualTo(416);
        assertThat(range("bytes=500-100").statusCode()).isEqualTo(200);
    }

    @Test
    void ifRangeHonorsOnlyTheCurrentStrongEtag() {
        var etag = head(ZIP).header("ETag");

        assertThat(given().header("Range", "bytes=100-").header("If-Range", etag)
                .get(ZIP).statusCode()).isEqualTo(206);
        assertThat(given().header("Range", "bytes=100-").header("If-Range", "\"z1-doesnotmatch\"")
                .get(ZIP).statusCode()).isEqualTo(200);
    }

    @Test
    void completeDownloadIsRecordedPartialIsNot() throws Exception {
        long before = zipEvents();
        range("bytes=0-99");
        assertThat(zipEvents()).isEqualTo(before);
        get(ZIP).then().statusCode(200);
        assertThat(zipEvents()).isEqualTo(before + 1);
    }

    @Test
    void indexerUnlocksTheZipDownload() throws Exception {
        // Reset recording 200 to the unindexed state — another test may already have run the
        // indexer, which touches all recordings.
        TestDataResource.resetUnindexedRecording();
        given().header("X-Admin-Token", TestDataResource.ADMIN_TOKEN)
                .post("/api/admin/reload").then().statusCode(200);

        var unindexed = "/files/zip/" + UNINDEXED_RECORDING_ID;
        get(unindexed).then().statusCode(404);

        given().header("X-Admin-Token", TestDataResource.ADMIN_TOKEN)
                .post("/api/admin/index-checksums").then().statusCode(202);
        for (int i = 0; i < 100 && statusBody().contains("\"running\":true"); i++) {
            Thread.sleep(100);
        }
        assertThat(statusBody()).contains("\"running\":false");

        head(unindexed).then()
                .statusCode(200)
                .header("Accept-Ranges", "bytes");
        assertThat(get(unindexed).asByteArray()).hasSizeGreaterThan(TestDataResource.PART_SIZE);
    }

    // ---------- helpers ----------

    private static Response range(String range) {
        return given().header("Range", range).get(ZIP);
    }

    private static String statusBody() {
        return given().header("X-Admin-Token", TestDataResource.ADMIN_TOKEN)
                .get("/api/admin/index-checksums").asString();
    }

    @SneakyThrows
    private static long zipEvents() {
        return Files.readAllLines(TestDataResource.statsLog).stream()
                .filter(line -> line.contains("\"id\":" + RECORDING_ID + ",\"format\":\"zip\""))
                .count();
    }
}
