package org.radiomuseum.cohiradia.server;

import io.quarkus.mailer.MockMailbox;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.restassured.response.Response;
import io.restassured.specification.RequestSpecification;
import jakarta.inject.Inject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.radiomuseum.cohiradia.server.auth.AuthRepository;
import org.radiomuseum.cohiradia.server.auth.LoginService;

import java.time.Instant;
import java.util.UUID;
import java.util.regex.Pattern;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.radiomuseum.cohiradia.server.TestDataResource.ADMIN_EMAIL;
import static org.radiomuseum.cohiradia.server.TestDataResource.ADMIN_TOKEN;
import static org.radiomuseum.cohiradia.server.TestDataResource.RECORDING_ID;

/** Who may reach what, the login by mail, signed download links and the access-request workflow. */
@QuarkusTest
@QuarkusTestResource(TestDataResource.class)
class AccessControlTest {

    private static final String ORIGIN = "https://cohiradia.radiomuseum.org";
    private static final String WAV = "/files/wav/" + RECORDING_ID;

    @Inject
    MockMailbox mailbox;

    @Inject
    AuthRepository repository;

    @BeforeEach
    void clearMailbox() {
        mailbox.clear();
    }

    // ---------- Paths and roles ----------

    @ParameterizedTest
    @ValueSource(strings = {"/files/wav/100?part=0", "/files/dat/100", "/files/zip/100", "/files/wavzip/100",
            "/files/metalink/100", "/files/torrent/100", "/files/ws/100/TESTREC/part0.wav",
            "/view/recordings", "/view/recordings/100", "/view/metadata", "/view/download/100",
            "/view2/recordings/", "/view2/recordings/100", "/view2/stats", "/view2/admin/users",
            "/api/stats/overview", "/api/admin/users", "/api/admin/access-requests", "/unknown",
            "/api/metadata/../stats/overview", "/api/metadata/%2e%2e/stats/overview",
            "/api/metadata%2F..%2Fstats%2Foverview", "/api/metadata/..%2F..%2Fview/recordings",
            "/view2/css/app.css/../../recordings/", "//view/recordings", "/view;x/recordings"})
    void anonymousIsRejected(String path) {
        given().urlEncodingEnabled(false).get(path).then().statusCode(401);
        given().urlEncodingEnabled(false).head(path).then().statusCode(401);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/metadata", "/api/metadata/100", "/api/metadata/info-metadata",
            "/view2/css/app.css", "/view2/login", "/view2/access"})
    void publicPathsNeedNoLogin(String path) {
        given().get(path).then().statusCode(200);
    }

    @Test
    void browserIsSentToTheLoginAndBack() {
        browser().get("/view/recordings/100").then().statusCode(303)
                .header("Location", "/view2/login?next=%2Fview%2Frecordings%2F100");
        browser().get(WAV + "?part=0").then().statusCode(303);
        given().get("/view2/login?next=/view/recordings/100").then().body(containsString("value=\"/view/recordings/100\""));
        given().get("/view2/login?next=//evil.example").then().body(not(containsString("evil")));
    }

    @Test
    void userMayDownloadButNotAdminister() {
        long id = newUser();
        as(id).get("/view2/recordings/").then().statusCode(200).body(not(containsString("/view2/admin/users")));
        as(id).get("/view/recordings").then().statusCode(200);
        as(id).get(WAV + "?part=0").then().statusCode(200);
        as(id).get("/view2/stats").then().statusCode(403);
        as(id).get("/api/stats/overview").then().statusCode(403);
        as(id).get("/view2/admin/users").then().statusCode(403);
        as(id).header("Origin", ORIGIN).post("/api/admin/reload").then().statusCode(403);
    }

    @Test
    void adminTokenOnlyOpensTheAdminApi() {
        given().header("X-Admin-Token", ADMIN_TOKEN).get("/api/admin/users").then().statusCode(200);
        given().header("X-Admin-Token", ADMIN_TOKEN).get("/api/stats/overview").then().statusCode(401);
        given().header("X-Admin-Token", ADMIN_TOKEN).get(WAV + "?part=0").then().statusCode(401);
    }

    @Test
    void foreignPagesCannotUseTheAdminSession() {
        as(1).post("/api/admin/reload").then().statusCode(403);
        as(1).header("Origin", "https://www.radiomuseum.org").post("/api/admin/reload").then().statusCode(403);
        as(1).header("Origin", ORIGIN).post("/api/admin/reload").then().statusCode(200);
    }

    @Test
    void forgedAndExpiredSessionsAreRejected() {
        var past = Instant.now().getEpochSecond() - 1;
        var future = past + 3600;
        for (var cookie : new String[]{"", "1", "1.2.3", "1." + future + ".00", "x.y.z",
                SignedIn.session(1).replaceFirst("^1\\.", "2."),
                "1." + past + "." + SignedIn.sign("session|1|" + past),
                "1." + future + "." + SignedIn.sign("download|" + WAV + "|0|1|" + future)}) {
            given().cookie(SignedIn.COOKIE, cookie).get("/view2/recordings/").then().statusCode(401);
        }
    }

    // ---------- Signed download links ----------

    @Test
    void signedLinkWorksWithoutSessionForExactlyThatDownload() {
        var link = signedLink(newUser(), WAV + "?part=0");
        assertThat(link).startsWith(WAV + "?part=0&u=");
        given().get(link).then().statusCode(200);
        given().head(link).then().statusCode(200);
        given().header("Range", "bytes=500-").get(link).then().statusCode(206);

        given().get(link.replace("part=0", "part=1")).then().statusCode(401);
        given().get(link + "&part=1").then().statusCode(401);
        given().get(link.replace("/wav/", "/dat/")).then().statusCode(401);
        given().get(link.replace("u=", "u=1")).then().statusCode(401);
        given().get(link.replaceFirst("exp=\\d", "exp=9")).then().statusCode(401);
        given().get(link.replace(WAV, "/view2/recordings/")).then().statusCode(401);
        given().header("Origin", ORIGIN).post(link).then().statusCode(403);
    }

    @Test
    void expiredLinkIsRejectedButRenewedForSignedInUsers() {
        long past = Instant.now().getEpochSecond() - 1;
        var link = WAV + "?part=0&u=1&exp=" + past + "&sig=" + SignedIn.sign("download|" + WAV + "|0|1|" + past);
        given().get(link).then().statusCode(401);
        as(1).get(link).then().statusCode(200);
    }

    @Test
    void metalinkUrlsWorkWithoutSession() {
        var url = as(1).get("/files/metalink/100").xmlPath().getString("metalink.file[1].url");
        given().get(url.replace(ORIGIN, "")).then().statusCode(200);
    }

    @Test
    void blockingAUserInvalidatesSessionAndLinks() {
        long id = newUser();
        var link = signedLink(id, "/files/dat/100");
        changeUser(id, "{\"active\":false}").then().statusCode(200);
        given().get(link).then().statusCode(401);
        as(id).get("/view2/recordings/").then().statusCode(401);
    }

    @Test
    void torrentsAreDisabledByDefault() {
        as(1).get("/files/torrent/100").then().statusCode(404);
        as(1).get("/files/ws/100/TESTREC/part0.wav").then().statusCode(404);
    }

    // ---------- Login ----------

    @Test
    void loginLinkWorksOnceAndSetsASafeCookie() {
        form().formParam("email", " Admin@Example.org ").formParam("next", "/view/recordings/100")
                .post("/view2/login").then().statusCode(200);
        var token = mailedToken(ADMIN_EMAIL);

        // Opening the link alone (as mail scanners do) must not use it up.
        given().get("/view2/login/confirm?token=" + token).then().statusCode(200);

        var response = form().redirects().follow(false).formParam("token", token).post("/view2/login/confirm");
        response.then().statusCode(303).header("Location", "/view/recordings/100");
        assertThat(response.header("Set-Cookie")).contains("HttpOnly").contains("Secure").contains("SameSite=Lax");
        given().cookie(SignedIn.COOKIE, response.cookie(SignedIn.COOKIE))
                .get("/view2/admin/users").then().statusCode(200);

        form().formParam("token", token).post("/view2/login/confirm").then().statusCode(400);
    }

    @Test
    void loginDoesNotRevealUnknownAddresses() {
        long id = newUser();
        var known = form().formParam("email", repository.findUser(id).orElseThrow().email()).post("/view2/login");
        mailbox.clear();
        var unknown = form().formParam("email", "nobody@example.org").post("/view2/login");
        assertThat(unknown.statusCode()).isEqualTo(known.statusCode());
        assertThat(unknown.asString()).isEqualTo(known.asString());
        assertThat(mailbox.getTotalMessagesSent()).isZero();
    }

    @Test
    void redirectTargetsStayInsideTheApplication() {
        assertThat(LoginService.isLocalTarget("/files/wav/100?part=0")).isTrue();
        assertThat(LoginService.isLocalTarget("/view2/recordings/")).isTrue();
        for (var target : new String[]{null, "", "/", "//evil.example", "https://evil.example", "/\\evil.example",
                "/view/\\evil", "/view/a\r\nSet-Cookie: x", "/viewer", "/view2/logout"}) {
            assertThat(LoginService.isLocalTarget(target)).as(target).isFalse();
        }
    }

    // ---------- Access requests ----------

    @Test
    void approvedRequestBecomesAUser() {
        var email = randomEmail();
        requestAccess(email, "<b>Eve</b>", "I collect recordings");
        assertThat(repository.requests()).noneMatch(r -> r.email().equals(email));

        var token = mailedToken(email);
        form().formParam("token", token).post("/view2/access/confirm").then().statusCode(200);
        form().formParam("token", token).post("/view2/access/confirm").then().statusCode(400);
        assertThat(mailbox.getMailsSentTo(ADMIN_EMAIL)).hasSize(1);
        as(1).get("/view2/admin/users").then().statusCode(200)
                .body(containsString("&lt;b&gt;Eve")).body(not(containsString("<b>Eve")));

        // Not approved yet: no login mail.
        mailbox.clear();
        form().formParam("email", email).post("/view2/login").then().statusCode(200);
        assertThat(mailbox.getTotalMessagesSent()).isZero();

        decide(email, true).then().statusCode(200);
        assertThat(mailbox.getMailsSentTo(email)).hasSize(1);
        var user = repository.findUser(email).orElseThrow();
        assertThat(user.active()).isTrue();
        assertThat(user.admin()).isFalse();
        assertThat(user.createdBy()).isEqualTo(ADMIN_EMAIL);

        mailbox.clear();
        form().formParam("email", email).post("/view2/login").then().statusCode(200);
        assertThat(mailedToken(email)).isNotBlank();
    }

    @Test
    void rejectedRequestGetsNoAccess() {
        var email = randomEmail();
        requestAccess(email, "Mallory", "because");
        form().formParam("token", mailedToken(email)).post("/view2/access/confirm");
        long id = requestId(email);
        decide(email, false).then().statusCode(200);
        assertThat(repository.findUser(email)).isEmpty();
        decide(id, true).then().statusCode(409);
        assertThat(repository.findUser(email)).isEmpty();
    }

    @Test
    void incompleteRequestsAndForeignFormsAreRejected() {
        form().formParam("name", "A").formParam("email", "not-an-address").formParam("reason", "x")
                .post("/view2/access").then().statusCode(400);
        form().formParam("name", "A").formParam("email", randomEmail()).post("/view2/access").then().statusCode(400);
        given().contentType("application/x-www-form-urlencoded").header("Origin", "https://evil.example")
                .formParam("email", ADMIN_EMAIL).post("/view2/login").then().statusCode(401);
        assertThat(mailbox.getTotalMessagesSent()).isZero();
    }

    @Test
    void lastAdminCannotBeRemoved() {
        changeUser(1, "{\"admin\":false}").then().statusCode(409);
        changeUser(1, "{\"active\":false}").then().statusCode(409);
        long id = newUser();
        changeUser(id, "{\"admin\":true}").then().statusCode(200);
        as(id).get("/api/stats/overview").then().statusCode(200);
        changeUser(id, "{\"admin\":false}").then().statusCode(200);
        as(id).get("/api/stats/overview").then().statusCode(403);
    }

    // ---------- Helpers ----------

    private static RequestSpecification as(long userId) {
        return given().cookie(SignedIn.COOKIE, SignedIn.session(userId));
    }

    private static RequestSpecification browser() {
        return given().header("Accept", "text/html,*/*").redirects().follow(false);
    }

    private static RequestSpecification form() {
        return given().contentType("application/x-www-form-urlencoded").header("Origin", ORIGIN);
    }

    private static String randomEmail() {
        return UUID.randomUUID() + "@example.org";
    }

    private long newUser() {
        return repository.saveUser(randomEmail(), "Test", false, "test").id();
    }

    private static String signedLink(long userId, String url) {
        return as(userId).redirects().follow(false).get(url).then().statusCode(302).extract().header("Location");
    }

    private static Response changeUser(long id, String json) {
        return as(1).header("Origin", ORIGIN).contentType("application/json").body(json).patch("/api/admin/users/" + id);
    }

    private static void requestAccess(String email, String name, String reason) {
        form().formParam("name", name).formParam("email", email).formParam("reason", reason)
                .post("/view2/access").then().statusCode(200);
    }

    private long requestId(String email) {
        return repository.requests().stream().filter(r -> r.email().equals(email)).findFirst().orElseThrow().id();
    }

    private Response decide(String email, boolean approve) {
        return decide(requestId(email), approve);
    }

    private static Response decide(long id, boolean approve) {
        return as(1).header("Origin", ORIGIN).contentType("application/json")
                .body("{\"approve\":" + approve + ",\"comment\":\"\"}")
                .post("/api/admin/access-requests/" + id + "/decision");
    }

    private String mailedToken(String email) {
        var mails = mailbox.getMailsSentTo(email);
        assertThat(mails).hasSize(1);
        var matcher = Pattern.compile("token=([0-9a-f]{64})").matcher(mails.get(0).getText());
        assertThat(matcher.find()).isTrue();
        return matcher.group(1);
    }
}
