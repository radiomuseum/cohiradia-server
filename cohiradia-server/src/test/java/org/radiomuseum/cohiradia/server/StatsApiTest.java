package org.radiomuseum.cohiradia.server;

import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import static io.restassured.RestAssured.get;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests for the stats API against the fixed events seeded by {@link TestDataResource}. All
 * assertions use bounded from/to ranges so download events created by other test classes (which
 * carry today's timestamp) cannot interfere.
 */
@QuarkusTest
@QuarkusTestResource(TestDataResource.class)
@ExtendWith(SignedIn.class)
class StatsApiTest {

    @Test
    void monthlySeriesFillsEmptyMonthsWithZero() {
        var buckets = get("/api/stats/downloads/series?granularity=month&from=2025-08-01&to=2025-11-30")
                .then().statusCode(200)
                .extract().jsonPath();
        assertThat(buckets.getList("bucket")).containsExactly("2025-08", "2025-09", "2025-10", "2025-11");
        assertThat(buckets.getList("count", Integer.class)).containsExactly(1, 2, 0, 2);
    }

    @Test
    void utcEventOnMonthBoundaryLandsInNovemberWhenBucketedInZurich() {
        // 2025-10-31T23:30Z is already November 1st in Europe/Zurich — and ISO week 44.
        var weekly = get("/api/stats/downloads/series?granularity=week&from=2025-11-01&to=2025-11-30")
                .then().statusCode(200)
                .extract().jsonPath();
        assertThat(weekly.getList("bucket")).startsWith("2025-W44", "2025-W45");
        assertThat(weekly.getList("count", Integer.class)).startsWith(1, 1);
    }

    @Test
    void dailySeriesFilteredToOneRecording() {
        var daily = get("/api/stats/downloads/series?granularity=day&from=2025-09-01&to=2025-09-03&id=1")
                .then().statusCode(200)
                .extract().jsonPath();
        assertThat(daily.getList("bucket")).containsExactly("2025-09-01", "2025-09-02", "2025-09-03");
        assertThat(daily.getList("count", Integer.class)).containsExactly(0, 1, 0);
    }

    @Test
    void unknownGranularityIsRejected() {
        get("/api/stats/downloads/series?granularity=quarter").then().statusCode(400);
    }

    @Test
    void invalidDateIsRejected() {
        get("/api/stats/downloads/series?granularity=month&from=31.10.2025").then().statusCode(400);
    }

    @Test
    void overviewIsLimitedToTheRequestedRange() {
        var overview = get("/api/stats/overview?from=2025-09-01&to=2025-09-30")
                .then().statusCode(200)
                .extract().jsonPath();
        assertThat(overview.getLong("totalDownloads")).isEqualTo(2);
        assertThat(overview.getLong("distinctRecordings")).isEqualTo(2);
        assertThat(overview.getLong("totalBytes")).isEqualTo(5000);
    }

    @Test
    void totalsAreLimitedToTheRequestedRange() {
        var totals = get("/api/stats/downloads/totals?from=2025-11-01&to=2025-11-30")
                .then().statusCode(200)
                .extract().jsonPath();
        assertThat(totals.getList("id", Integer.class)).containsExactlyInAnyOrder(1, 2);
        assertThat(totals.getList("total", Integer.class)).containsExactly(1, 1);
    }
}
