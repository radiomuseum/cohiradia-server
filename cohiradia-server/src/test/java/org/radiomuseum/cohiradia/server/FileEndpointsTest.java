package org.radiomuseum.cohiradia.server;

import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.restassured.response.Response;
import lombok.SneakyThrows;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.zip.ZipInputStream;

import static io.restassured.RestAssured.get;
import static io.restassured.RestAssured.given;
import static io.restassured.RestAssured.head;
import static org.assertj.core.api.Assertions.assertThat;
import static org.radiomuseum.cohiradia.server.TestDataResource.DAT_HEADER_BYTES;
import static org.radiomuseum.cohiradia.server.TestDataResource.PART_SIZE;
import static org.radiomuseum.cohiradia.server.TestDataResource.RECORDING_ID;

/**
 * End-to-end tests for the file download endpoints: HEAD headers, full GETs, range requests /
 * resume and their effect on the download statistics.
 */
@QuarkusTest
@QuarkusTestResource(TestDataResource.class)
class FileEndpointsTest {

    private static final String WAV = "/files/wav/" + RECORDING_ID;
    private static final String DAT = "/files/dat/" + RECORDING_ID;
    private static final String ZIP = "/files/wavzip/" + RECORDING_ID;
    private static final int DAT_TOTAL = 2 * (PART_SIZE - DAT_HEADER_BYTES);

    // ---------- HEAD ----------

    @Test
    void headWavReturnsExactSizeAndResumability() {
        head(WAV + "?part=0").then()
                .statusCode(200)
                .header("Content-Length", String.valueOf(PART_SIZE))
                .header("Accept-Ranges", "bytes")
                .header("Last-Modified", org.hamcrest.Matchers.notNullValue())
                .header("Content-Disposition", "attachment; filename=\"part0.wav\"");
    }

    @Test
    void headDatReturnsConcatenatedSizeAfterHeaderStripping() {
        head(DAT).then()
                .statusCode(200)
                .header("Content-Length", String.valueOf(DAT_TOTAL))
                .header("Accept-Ranges", "bytes");
    }

    @Test
    void headZipHasNoContentLengthAndNoRanges() {
        var response = head(ZIP).then()
                .statusCode(200)
                .header("Accept-Ranges", "none")
                .header("Last-Modified", org.hamcrest.Matchers.notNullValue())
                .extract();
        assertThat(response.header("Content-Length")).isIn(null, "0");
    }

    @Test
    void unknownRecordingAndPartAre404() {
        head("/files/wav/999?part=0").then().statusCode(404);
        head(WAV + "?part=7").then().statusCode(404);
        get("/files/dat/999").then().statusCode(404);
    }

    // ---------- Full GET ----------

    @Test
    @SneakyThrows
    void getWavDeliversThePartFileExactly() {
        var response = get(WAV + "?part=0").then()
                .statusCode(200)
                .header("Content-Length", String.valueOf(PART_SIZE))
                .extract();
        assertThat(response.asByteArray()).isEqualTo(Files.readAllBytes(TestDataResource.part0));
    }

    @Test
    void getDatDeliversAllPartsWithHeadersStripped() {
        var response = get(DAT).then()
                .statusCode(200)
                .header("Content-Length", String.valueOf(DAT_TOTAL))
                .extract();
        assertThat(response.asByteArray()).isEqualTo(datStream());
    }

    @Test
    @SneakyThrows
    void getZipContainsBothPartsUncorrupted() {
        var body = get(ZIP).then().statusCode(200).extract().asByteArray();
        try (var zip = new ZipInputStream(new ByteArrayInputStream(body))) {
            assertThat(zip.getNextEntry().getName()).isEqualTo("part0.wav");
            assertThat(zip.readAllBytes()).isEqualTo(Files.readAllBytes(TestDataResource.part0));
            assertThat(zip.getNextEntry().getName()).isEqualTo("part1.wav");
            assertThat(zip.readAllBytes()).isEqualTo(Files.readAllBytes(TestDataResource.part1));
            assertThat(zip.getNextEntry()).isNull();
        }
    }

    // ---------- Range / resume ----------

    @Test
    @SneakyThrows
    void wavMidRangeDeliversExactSlice() {
        var response = getRange(WAV + "?part=0", "bytes=200-499");
        assertThat(response.statusCode()).isEqualTo(206);
        assertThat(response.header("Content-Range")).isEqualTo("bytes 200-499/" + PART_SIZE);
        assertThat(response.header("Content-Length")).isEqualTo("300");
        assertThat(response.asByteArray())
                .isEqualTo(Arrays.copyOfRange(Files.readAllBytes(TestDataResource.part0), 200, 500));
    }

    @Test
    @SneakyThrows
    void wavSuffixRangeDeliversLastBytes() {
        var response = getRange(WAV + "?part=0", "bytes=-100");
        assertThat(response.statusCode()).isEqualTo(206);
        assertThat(response.header("Content-Range")).isEqualTo("bytes 900-999/" + PART_SIZE);
        assertThat(response.asByteArray())
                .isEqualTo(Arrays.copyOfRange(Files.readAllBytes(TestDataResource.part0), 900, 1000));
    }

    @Test
    @SneakyThrows
    void wavOpenEndedRangeResumesToEndOfFile() {
        var response = getRange(WAV + "?part=0", "bytes=500-");
        assertThat(response.statusCode()).isEqualTo(206);
        assertThat(response.asByteArray())
                .isEqualTo(Arrays.copyOfRange(Files.readAllBytes(TestDataResource.part0), 500, 1000));
    }

    @Test
    void rangeOutsideTheFileIs416WithTotalLength() {
        var response = getRange(WAV + "?part=0", "bytes=9999-");
        assertThat(response.statusCode()).isEqualTo(416);
        assertThat(response.header("Content-Range")).isEqualTo("bytes */" + PART_SIZE);
    }

    @Test
    void invalidRangeIsIgnoredAndAnsweredWithTheFullFile() {
        var response = getRange(WAV + "?part=0", "bytes=500-200");
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.header("Content-Length")).isEqualTo(String.valueOf(PART_SIZE));
    }

    @Test
    void datRangeAcrossPartBoundaryMapsOffsetsCorrectly() {
        var response = getRange(DAT, "bytes=700-899");
        assertThat(response.statusCode()).isEqualTo(206);
        assertThat(response.header("Content-Range")).isEqualTo("bytes 700-899/" + DAT_TOTAL);
        assertThat(response.asByteArray()).isEqualTo(Arrays.copyOfRange(datStream(), 700, 900));
    }

    @Test
    void ifRangeMismatchForcesFullResponse() {
        var lastModified = head(WAV + "?part=0").header("Last-Modified");

        // Matching validator: the range is honored — a resume of the unchanged file is safe.
        assertThat(given().header("Range", "bytes=500-").header("If-Range", lastModified)
                .get(WAV + "?part=0").statusCode()).isEqualTo(206);

        // Stale validator: the client's partial download is outdated, serve the full file.
        assertThat(given().header("Range", "bytes=500-").header("If-Range", "Mon, 01 Jan 2001 00:00:00 GMT")
                .get(WAV + "?part=0").statusCode()).isEqualTo(200);
    }

    // ---------- Download statistics ----------

    @Test
    void fullDownloadIsRecordedOnce() {
        long before = statsEvents("\"format\":\"wav\",\"part\":1");
        get(WAV + "?part=1").then().statusCode(200);
        assertThat(statsEvents("\"format\":\"wav\",\"part\":1")).isEqualTo(before + 1);
    }

    @Test
    void partialRangeResponseIsNotRecorded() {
        long before = statsEvents("\"format\":\"dat\"");
        getRange(DAT, "bytes=0-99");
        assertThat(statsEvents("\"format\":\"dat\"")).isEqualTo(before);
    }

    @Test
    void rangeCoveringTheWholeFileCountsAsDownload() {
        long before = statsEvents("\"format\":\"wav\",\"part\":0");
        assertThat(getRange(WAV + "?part=0", "bytes=0-").statusCode()).isEqualTo(206);
        assertThat(statsEvents("\"format\":\"wav\",\"part\":0")).isEqualTo(before + 1);
    }

    @Test
    void headDoesNotCountAsDownload() {
        long before = statsEvents("\"id\":" + RECORDING_ID);
        head(WAV + "?part=0");
        head(DAT);
        head(ZIP);
        assertThat(statsEvents("\"id\":" + RECORDING_ID)).isEqualTo(before);
    }

    // ---------- Helpers ----------

    private static Response getRange(String url, String range) {
        return given().header("Range", range).get(url);
    }

    /** The logical dat stream: both part files concatenated, each without its 216-byte header. */
    @SneakyThrows
    private static byte[] datStream() {
        var p0 = Files.readAllBytes(TestDataResource.part0);
        var p1 = Files.readAllBytes(TestDataResource.part1);
        var out = new byte[DAT_TOTAL];
        System.arraycopy(p0, DAT_HEADER_BYTES, out, 0, PART_SIZE - DAT_HEADER_BYTES);
        System.arraycopy(p1, DAT_HEADER_BYTES, out, PART_SIZE - DAT_HEADER_BYTES, PART_SIZE - DAT_HEADER_BYTES);
        return out;
    }

    /** Number of persisted download events whose JSON line contains the marker. */
    @SneakyThrows
    private static long statsEvents(String marker) {
        return Files.readAllLines(TestDataResource.statsLog).stream()
                .filter(line -> line.contains(marker))
                .count();
    }
}
