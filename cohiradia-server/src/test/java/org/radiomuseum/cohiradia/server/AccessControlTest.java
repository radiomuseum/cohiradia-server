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
import org.radiomuseum.cohiradia.server.auth.session.SessionService;
import org.radiomuseum.cohiradia.server.auth.store.AuthRepository;
import org.radiomuseum.cohiradia.server.i18n.Language;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.radiomuseum.cohiradia.server.TestDataResource.ADMIN_EMAIL;
import static org.radiomuseum.cohiradia.server.TestDataResource.ADMIN_TOKEN;
import static org.radiomuseum.cohiradia.server.TestDataResource.RECORDING_ID;

/** Who may reach what, the login by mail, signed download links and the access-request workflow. */
@QuarkusTest
@QuarkusTestResource(TestDataResource.class)
class AccessControlTest {

    private static final String ORIGIN = "https://archive.cohiradia.org";
    private static final String SITE = "https://www.cohiradia.org";
    private static final String WAV = "/files/wav/" + RECORDING_ID;

    @Inject
    MockMailbox mailbox;

    @Inject
    AuthRepository repository;

    @Inject
    SessionService sessions;

    @BeforeEach
    void clearMailbox() {
        mailbox.clear();
    }

    // ---------- Paths and roles ----------

    @ParameterizedTest
    @ValueSource(strings = {"/files/wav/100?part=0", "/files/dat/100", "/files/zip/100", "/files/wavzip/100",
            "/files/metalink/100", "/files/torrent/100", "/files/ws/100/TESTREC/part0.wav",
            "/view/recordings", "/view/recordings/", "/view/recordings/100", "/view/stats", "/view/unknown", "/view/admin/users",
            "/api/stats/overview", "/api/admin/users", "/api/admin/access-requests", "/unknown",
            "/api/metadata/../stats/overview", "/api/metadata/%2e%2e/stats/overview",
            "/view/css/app.css/../../recordings/", "//view/recordings", "/view;x/recordings"})
    void anonymousIsRejected(String path) {
        given().urlEncodingEnabled(false).get(path).then().statusCode(401);
        given().urlEncodingEnabled(false).head(path).then().statusCode(401);
    }

    /** Quarkus refuses paths that change their meaning when decoded, even for admins (CVE-2026-121844). */
    @ParameterizedTest
    @ValueSource(strings = {"/api/metadata%2F..%2Fstats%2Foverview", "/api/metadata/..%2F..%2Fview/recordings"})
    void ambiguousPathsAreRefused(String path) {
        given().urlEncodingEnabled(false).get(path).then().statusCode(400);
        as(1).urlEncodingEnabled(false).get(path).then().statusCode(400);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/metadata", "/api/metadata/100", "/api/metadata/info-metadata",
            "/api/userinfo", "/api/health", "/view/css/app.css", "/view/login", "/view/access"})
    void publicPathsNeedNoLogin(String path) {
        given().get(path).then().statusCode(200);
    }

    @Test
    void browserIsSentToTheLoginAndBack() {
        browser().get("/view/recordings/100").then().statusCode(303)
                .header("Location", "/view/login?next=%2Fview%2Frecordings%2F100");
        browser().get(WAV + "?part=0").then().statusCode(303);
        given().get("/view/login?next=/view/recordings/100").then().body(containsString("value=\"/view/recordings/100\""));
        given().get("/view/login?next=//evil.example").then()
                .body(containsString("name=\"next\" value=\"\"")).body(not(containsString("=\"//evil")));
    }

    @Test
    void userMayDownloadButNotAdminister() {
        long id = newUser();
        as(id).get("/view/recordings/").then().statusCode(200).body(not(containsString("/view/admin/users")));
        as(id).get("/view/recordings").then().statusCode(200);
        as(id).get(WAV + "?part=0").then().statusCode(200);
        as(id).get("/view/stats").then().statusCode(403);
        as(id).get("/api/stats/overview").then().statusCode(403);
        as(id).get("/view/admin/users").then().statusCode(403);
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
        for (var cookie : new String[]{"", "1", "1.2.3", "1.2.magic-link.3", "1." + future + ".magic-link.00", "x.y.z",
                SignedIn.session(1).replaceFirst("^1\\.", "2."),
                "1." + past + ".magic-link." + SignedIn.sign("session|1|" + past + "|magic-link"),
                "1." + future + ".unknown." + SignedIn.sign("session|1|" + future + "|unknown"),
                "1." + future + ".magic-link." + SignedIn.sign("download|" + WAV + "|0|1|" + future)}) {
            given().cookie(SignedIn.COOKIE, cookie).get("/view/recordings/").then().statusCode(401);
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
        given().get(link.replace(WAV, "/view/recordings/")).then().statusCode(401);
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
        as(id).get("/view/recordings/").then().statusCode(401);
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
                .post("/view/login").then().statusCode(200);
        var token = mailedToken(ADMIN_EMAIL);

        // Opening the link alone (as mail scanners do) must not use it up.
        given().get("/view/login/confirm?token=" + token).then().statusCode(200);

        var response = form().redirects().follow(false).formParam("token", token).post("/view/login/confirm");
        response.then().statusCode(303).header("Location", "/view/recordings/100");
        assertThat(response.header("Set-Cookie")).contains("HttpOnly").contains("Secure").contains("SameSite=Lax");
        given().cookie(SignedIn.COOKIE, response.cookie(SignedIn.COOKIE))
                .get("/view/admin/users").then().statusCode(200);

        form().formParam("token", token).post("/view/login/confirm").then().statusCode(400);
    }

    @Test
    void rememberedSessionLastsThirtyDaysOthersEndWithTheBrowser() {
        long id = newUser();
        var email = repository.findUser(id).orElseThrow().email();
        long now = Instant.now().getEpochSecond();

        var plain = signIn(email, null);
        assertThat(plain.header("Set-Cookie")).doesNotContain("Max-Age").doesNotContain("Expires");
        assertThat(expiry(plain) - now).isBetween(12 * 3600L, 12 * 3600L + 60);

        var remembered = signIn(email, "true");
        assertThat(remembered.header("Set-Cookie")).contains("Max-Age=" + 30 * 86400);
        assertThat(expiry(remembered) - now).isBetween(30 * 86400L, 30 * 86400L + 60);
    }

    private Response signIn(String email, String remember) {
        mailbox.clear();
        form().formParam("email", email).post("/view/login");
        var token = mailedToken(email);
        given().get("/view/login/confirm?token=" + token).then()
                .body(containsString("Keep me signed in for 30 days")).body(not(containsString("checked")));
        var request = form().redirects().follow(false).formParam("token", token);
        return (remember == null ? request : request.formParam("remember", remember)).post("/view/login/confirm");
    }

    private static long expiry(Response response) {
        return Long.parseLong(response.cookie(SignedIn.COOKIE).split("\\.")[1]);
    }

    @Test
    void accessConfirmationHasNoRememberChoice() {
        given().get("/view/access/confirm?token=x").then().body(not(containsString("signed in")));
    }

    @Test
    void loginDoesNotRevealUnknownAddresses() {
        long id = newUser();
        var email = repository.findUser(id).orElseThrow().email();
        var known = form().formParam("email", email).post("/view/login");
        mailbox.clear();
        var unknown = form().formParam("email", "nobody@example.org").post("/view/login");
        assertThat(unknown.statusCode()).isEqualTo(known.statusCode());
        // The page repeats the address that was entered, nothing else may differ.
        assertThat(unknown.asString()).contains("nobody@example.org")
                .isEqualTo(known.asString().replace(email, "nobody@example.org"));
        assertThat(mailbox.getTotalMessagesSent()).isZero();
    }

    @Test
    void redirectTargetsStayInsideTheApplication() {
        assertThat(SessionService.isLocalTarget("/files/wav/100?part=0")).isTrue();
        assertThat(SessionService.isLocalTarget("/view/recordings/")).isTrue();
        for (var target : new String[]{null, "", "/", "//evil.example", "https://evil.example", "/\\evil.example",
                "/view/\\evil", "/view/a\r\nSet-Cookie: x", "/viewer", "/view/logout"}) {
            assertThat(SessionService.isLocalTarget(target)).as(target).isFalse();
        }
    }

    // ---------- Static site www.cohiradia.org ----------

    @Test
    void userInfoReportsTheSession() {
        given().get("/api/userinfo").then().statusCode(200).header("Cache-Control", "no-store")
                .body(equalTo("{\"authenticated\":false}"));
        long id = newUser();
        as(id).get("/api/userinfo").then().statusCode(200)
                .body("authenticated", equalTo(true)).body("name", equalTo("Test")).body("roles", equalTo(List.of("user")));
        as(1).get("/api/userinfo").then().body("roles", equalTo(List.of("admin", "user")));
        changeUser(id, "{\"active\":false}");
        as(id).get("/api/userinfo").then().statusCode(200).body(equalTo("{\"authenticated\":false}"));
    }

    @Test
    void onlyTheSiteMayReadUserInfoWithCookies() {
        as(1).header("Origin", SITE).get("/api/userinfo").then().header("Vary", containsString("Origin"))
                .header("Access-Control-Allow-Origin", SITE).header("Access-Control-Allow-Credentials", "true");
        for (var origin : new String[]{"https://cohiradia.org.evil.example", "http://www.cohiradia.org", "null"}) {
            as(1).header("Origin", origin).get("/api/userinfo").then().header("Access-Control-Allow-Origin", nullValue());
        }
        as(1).header("Origin", SITE).get("/api/admin/users").then().header("Access-Control-Allow-Origin", nullValue());
    }

    @Test
    void siteMaySignOutButNotAdminister() {
        given().contentType("application/x-www-form-urlencoded").header("Origin", SITE).redirects().follow(false)
                .formParam("next", SITE + "/de/archiv/").post("/view/logout").then().statusCode(303)
                .header("Location", SITE + "/de/archiv/").cookie(SignedIn.COOKIE, "");
        form().redirects().follow(false).formParam("next", "https://evil.example/").post("/view/logout").then()
                .header("Location", "/view/login");
        as(1).header("Origin", SITE).post("/api/admin/reload").then().statusCode(403);
        given().contentType("application/x-www-form-urlencoded").header("Origin", SITE)
                .formParam("email", ADMIN_EMAIL).post("/view/login").then().statusCode(401);
    }

    @Test
    void signOutWorksWhenTheBrowserHidesTheOrigin() {
        as(1).header("Origin", "null").header("Sec-Fetch-Site", "same-site").redirects().follow(false)
                .post("/view/logout").then().statusCode(303).cookie(SignedIn.COOKIE, "");
        as(1).redirects().follow(false).post("/view/logout").then().statusCode(303).cookie(SignedIn.COOKIE, "");
        as(1).header("Origin", "null").header("Sec-Fetch-Site", "cross-site").post("/view/logout").then().statusCode(403);
        as(1).header("Origin", "https://evil.example").post("/view/logout").then().statusCode(403);
        // Only the sign-out is that lenient.
        as(1).header("Origin", "null").header("Sec-Fetch-Site", "same-site").post("/api/admin/reload").then().statusCode(403);
        assertThat(as(1).redirects().follow(false).get("/view/logout").then().statusCode(303)
                .header("Location", "/view/recordings/").extract().cookies()).doesNotContainKey(SignedIn.COOKIE);
    }

    @Test
    void loginReturnsToTheSite() {
        var page = SITE + "/de/archiv/detail/?id=100";
        given().queryParam("next", page).get("/view/login").then().body(containsString("value=\"" + page + "\""));
        form().formParam("email", ADMIN_EMAIL).formParam("next", page).post("/view/login");
        form().redirects().follow(false).formParam("token", mailedToken(ADMIN_EMAIL)).post("/view/login/confirm")
                .then().statusCode(303).header("Location", page);
        for (var target : new String[]{SITE, SITE + ".evil.example/", SITE + "@evil.example/", "http://www.cohiradia.org/",
                SITE + "/\\evil", SITE + "/a\r\nX: y", SITE + "/ü", "javascript:alert(1)", "//www.cohiradia.org/"}) {
            assertThat(sessions.isAllowedTarget(target)).as(target).isFalse();
        }
    }

    // ---------- Access requests ----------

    @Test
    void approvedRequestBecomesAUser() {
        var email = randomEmail();
        requestAccess(email, "<b>Eve</b>", "I collect recordings");
        assertThat(repository.requests()).noneMatch(r -> r.email().equals(email));

        var token = mailedToken(email);
        form().formParam("token", token).post("/view/access/confirm").then().statusCode(200);
        form().formParam("token", token).post("/view/access/confirm").then().statusCode(400);
        assertThat(mailbox.getMailsSentTo(ADMIN_EMAIL)).hasSize(1);
        as(1).get("/view/admin/users").then().statusCode(200)
                .body(containsString("&lt;b&gt;Eve")).body(not(containsString("<b>Eve")));

        // Not approved yet: no login mail.
        mailbox.clear();
        form().formParam("email", email).post("/view/login").then().statusCode(200);
        assertThat(mailbox.getTotalMessagesSent()).isZero();

        decide(email, true).then().statusCode(200);
        assertThat(mailbox.getMailsSentTo(email)).hasSize(1);
        var user = repository.findUser(email).orElseThrow();
        assertThat(user.active()).isTrue();
        assertThat(user.admin()).isFalse();
        assertThat(user.createdBy()).isEqualTo(ADMIN_EMAIL);

        mailbox.clear();
        form().formParam("email", email).post("/view/login").then().statusCode(200);
        assertThat(mailedToken(email)).isNotBlank();
    }

    @Test
    void activeUserAskingForAccessIsPointedToTheLogin() {
        var email = repository.findUser(newUser()).orElseThrow().email();
        requestAccess(email, "Eve", "again");
        assertThat(mailbox.getMailsSentTo(email)).hasSize(1);
        assertThat(mailbox.getMailsSentTo(email).get(0).getText()).contains("already has access").doesNotContain("token=");
    }

    @Test
    void loginForADownloadShowsAPageThatStartsIt() {
        form().formParam("email", ADMIN_EMAIL).formParam("next", WAV + "?part=0").post("/view/login");
        form().formParam("token", mailedToken(ADMIN_EMAIL)).post("/view/login/confirm").then().statusCode(200)
                .cookie(SignedIn.COOKIE).body(containsString("http-equiv=\"refresh\"")).body(containsString(WAV));
        form().redirects().follow(false).post("/view/logout").then().statusCode(303)
                .header("Location", "/view/login").cookie(SignedIn.COOKIE, "");
    }

    @Test
    void rejectedRequestGetsNoAccess() {
        var email = randomEmail();
        requestAccess(email, "Mallory", "because");
        form().formParam("token", mailedToken(email)).post("/view/access/confirm");
        long id = requestId(email);
        decide(email, false).then().statusCode(200);
        assertThat(repository.findUser(email)).isEmpty();
        decide(id, true).then().statusCode(409);
        assertThat(repository.findUser(email)).isEmpty();
    }

    @Test
    void incompleteRequestsAndForeignFormsAreRejected() {
        form().formParam("name", "A").formParam("email", "not-an-address").formParam("reason", "x")
                .post("/view/access").then().statusCode(400);
        form().formParam("name", "A").formParam("email", randomEmail()).post("/view/access").then().statusCode(400);
        given().contentType("application/x-www-form-urlencoded").header("Origin", "https://evil.example")
                .formParam("email", ADMIN_EMAIL).post("/view/login").then().statusCode(401);
        assertThat(mailbox.getTotalMessagesSent()).isZero();
    }

    @Test
    void mailsAreRenderedAsPlainText() {
        var email = randomEmail();
        requestAccess(email, "O'Neil & <Co>", "first line\nsecond \"line\"");
        assertThat(mailbox.getMailsSentTo(email).get(0).getText()).contains("valid for 24 hours").doesNotContain("O'Neil");
        form().formParam("token", mailedToken(email)).post("/view/access/confirm");
        assertThat(mailbox.getMailsSentTo(ADMIN_EMAIL).get(0).getText())
                .contains("Name: O'Neil & <Co>\n", "first line\nsecond \"line\"\n", ORIGIN + "/view/admin/users\n");

        mailbox.clear();
        as(1).header("Origin", ORIGIN).contentType("application/json").body("{\"approve\":false,\"comment\":\"Too short & vague\"}")
                .post("/api/admin/access-requests/" + requestId(email) + "/decision");
        assertThat(mailbox.getMailsSentTo(email).get(0).getText())
                .isEqualTo("Hello\n\nYour request for access to the Cohiradia archive was not approved.\n\nComment: Too short & vague\n");
    }

    @Test
    void formErrorsNameTheField() {
        form().formParam("name", "").post("/view/access").then().statusCode(400).body(containsString("enter your name"));
        form().formParam("name", "A").formParam("email", "x").post("/view/access").then().body(containsString("valid e-mail"));
        form().formParam("name", "A").formParam("email", "a@example.org").post("/view/access").then()
                .body(containsString("at most 2000 characters")).body(containsString("value=\"a@example.org\""));
        given().get("/view/access").then().body(not(containsString("field-error")));
        form().post("/view/access").then().statusCode(400).body(containsString("enter your name"))
                .body(containsString("valid e-mail")).body(containsString("at most 2000 characters"));
        form().formParam("email", "x\"y").formParam("next", WAV).post("/view/login").then().statusCode(400)
                .body(containsString("valid e-mail")).body(containsString("value=\"" + WAV + "\""))
                .body(containsString("value=\"x&quot;y\""));
    }

    @Test
    void mistypedAddressCanBeCorrected() {
        var request = form().formParam("name", "A <b>").formParam("email", "typo@example.org").formParam("reason", "\"why\"");
        request.post("/view/access").then().statusCode(200).body(containsString("value=\"A &lt;b&gt;\""))
                .body(containsString("value=\"typo@example.org\"")).body(containsString("value=\"&quot;why&quot;\""));
        mailbox.clear();
        form().formParam("name", "A").formParam("email", "typo@example.org").formParam("reason", "why").formParam("edit", "true")
                .post("/view/access").then().statusCode(200).body(containsString("value=\"typo@example.org\""))
                .body(containsString(">why</textarea>"));
        assertThat(mailbox.getTotalMessagesSent()).isZero();
        form().formParam("email", "typo@example.org").formParam("next", "/view/recordings/100").post("/view/login").then()
                .body(containsString("href=\"/view/login?next=%2Fview%2Frecordings%2F100\""));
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

    @Test
    void ownAccountCannotBeBlockedEvenWithAnotherAdmin() {
        long id = newUser();
        changeUser(id, "{\"admin\":true}").then().statusCode(200);
        changeUser(1, "{\"active\":false}").then().statusCode(409).body(containsString("own account"));
        changeUser(1, "{\"admin\":false}").then().statusCode(409).body(containsString("own account"));
        changeUser(id, "{\"admin\":false}").then().statusCode(200);
        as(1).get("/view/admin/users").then().body(containsString("data-user=\"" + id + "\""))
                .body(containsString("during setup")).body(not(containsString("initial-admin")));
    }

    @Test
    void deletingAUserRemovesRequestsSessionsAndLinks() {
        var email = randomEmail();
        requestAccess(email, "Eve", "why");
        form().formParam("token", mailedToken(email)).post("/view/access/confirm");
        decide(email, true).then().statusCode(200);
        long id = repository.findUser(email).orElseThrow().id();
        long other = newUser();
        var link = signedLink(id, "/files/wav/100?part=0");
        mailbox.clear();
        form().formParam("email", email).post("/view/login");
        var loginToken = mailedToken(email);

        deleteUser(id).then().statusCode(204);

        assertThat(repository.findUser(email)).isEmpty();
        assertThat(repository.requests()).noneMatch(r -> r.email().equals(email));
        assertThat(repository.findUser(other)).isPresent();
        as(id).get("/view/recordings/").then().statusCode(401);
        given().get(link).then().statusCode(401);
        form().formParam("token", loginToken).post("/view/login/confirm").then().statusCode(400);
        deleteUser(id).then().statusCode(404);

        // The address can apply again, and the new user gets a new id.
        assertThat(repository.saveUser(email, "Eve", false, Language.EN, "test").id()).isGreaterThan(other);
    }

    @Test
    void ownAccountLastAdminAndForeignPagesCannotDelete() {
        deleteUser(1).then().statusCode(409).body(containsString("own account"));
        given().header("X-Admin-Token", ADMIN_TOKEN).delete("/api/admin/users/1")
                .then().statusCode(409).body(containsString("last active admin"));
        long id = newUser();
        as(1).header("Origin", "https://evil.example").delete("/api/admin/users/" + id).then().statusCode(403);
        as(id).header("Origin", ORIGIN).delete("/api/admin/users/" + newUser()).then().statusCode(403);
        assertThat(repository.findUser(id)).isPresent();
        assertThat(repository.findUser(1)).isPresent();
    }

    @Test
    void nameAndMailLanguageCanBeChanged() {
        long id = newUser();
        changeUser(id, "{\"name\":\" Eva <b> \",\"language\":\"de\"}").then().statusCode(200);
        var user = repository.findUser(id).orElseThrow();
        assertThat(user.name()).isEqualTo("Eva <b>");
        assertThat(user.language()).isEqualTo(Language.DE);
        assertThat(user.active()).isTrue();
        changeUser(id, "{\"name\":\" \"}").then().statusCode(400);
        changeUser(id, "{\"name\":\"" + "x".repeat(101) + "\"}").then().statusCode(400);
    }

    @Test
    void signInIsRemembered() {
        long id = newUser();
        assertThat(repository.findUser(id).orElseThrow().lastSignIn()).isNull();
        var email = repository.findUser(id).orElseThrow().email();
        form().formParam("email", email).post("/view/login");
        assertThat(repository.findUser(id).orElseThrow().lastSignIn()).isNull();
        form().redirects().follow(false).formParam("token", mailedToken(email)).post("/view/login/confirm");
        assertThat(java.time.Instant.parse(repository.findUser(id).orElseThrow().lastSignIn()))
                .isAfter(java.time.Instant.now().minusSeconds(60));
    }

    @Test
    void menuShowsAdminsTheNumberOfOpenRequests() {
        var email = randomEmail();
        requestAccess(email, "Eve", "why");
        form().formParam("token", mailedToken(email)).post("/view/access/confirm");
        as(1).get("/view/recordings/").then().body(containsString("badge-count"));
        as(newUser()).get("/view/recordings/").then().body(not(containsString("badge-count")));
        decide(email, false);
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
        return repository.saveUser(randomEmail(), "Test", false, Language.EN, "test").id();
    }

    private static String signedLink(long userId, String url) {
        return as(userId).redirects().follow(false).get(url).then().statusCode(302).extract().header("Location");
    }

    private static Response changeUser(long id, String json) {
        return as(1).header("Origin", ORIGIN).contentType("application/json").body(json).patch("/api/admin/users/" + id);
    }

    private static Response deleteUser(long id) {
        return as(1).header("Origin", ORIGIN).contentType("application/json").delete("/api/admin/users/" + id);
    }

    private static void requestAccess(String email, String name, String reason) {
        form().formParam("name", name).formParam("email", email).formParam("reason", reason)
                .post("/view/access").then().statusCode(200);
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
