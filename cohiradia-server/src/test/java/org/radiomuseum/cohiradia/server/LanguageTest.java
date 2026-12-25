package org.radiomuseum.cohiradia.server;

import io.quarkus.mailer.MockMailbox;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.restassured.specification.RequestSpecification;
import jakarta.inject.Inject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.radiomuseum.cohiradia.server.auth.store.AccessRequestRepository;
import org.radiomuseum.cohiradia.server.auth.store.UserRepository;
import org.radiomuseum.cohiradia.server.i18n.Language;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Properties;
import java.util.UUID;
import java.util.regex.Pattern;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;

/** Pages and mails in German and English, and how the language is chosen. */
@QuarkusTest
@QuarkusTestResource(TestDataResource.class)
class LanguageTest {

    private static final String ORIGIN = "https://archive.cohiradia.org";

    @Inject
    MockMailbox mailbox;

    @Inject
    UserRepository users;

    @Inject
    AccessRequestRepository requests;

    @BeforeEach
    void clearMailbox() {
        mailbox.clear();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "/view/login | Send link | Link senden",
            "/view/access | Why do you need access? | Wofür benötigen Sie den Zugang?",
            "/view/login/confirm?token=x | Keep me signed in for 30 days | 30 Tage angemeldet bleiben",
            "/view/recordings/ | 2 recordings | 2 Aufnahmen",
            "/view/recordings/100 | Center frequency | Mittenfrequenz",
            "/view/stats | whole period | im gesamten Zeitraum",
            "/view/admin/users | Create user | Benutzer anlegen"})
    void everyPageExistsInBothLanguages(String path, String english, String german) {
        admin().get(path).then().statusCode(200).body(containsString(english))
                .body(containsString("<html lang=\"en\">")).body(not(containsString("{msg")));
        admin().header("Accept-Language", "de-CH,de;q=0.9,en;q=0.8").get(path).then().statusCode(200)
                .body(containsString(german)).body(containsString("<html lang=\"de\">")).body(not(containsString(english)));
    }

    @Test
    void parameterBeatsCookieBeatsBrowser() {
        given().header("Accept-Language", "fr,de;q=0.5,en;q=0.1").get("/view/login").then().body(containsString("Link senden"));
        given().header("Accept-Language", "fr").get("/view/login").then().body(containsString("Send link"));
        given().header("Accept-Language", "de").cookie("cohiradia_lang", "en").get("/view/login").then().body(containsString("Send link"));
        given().cookie("cohiradia_lang", "en").get("/view/login?lang=de").then()
                .body(containsString("Link senden")).cookie("cohiradia_lang", "de");
        given().get("/view/login?lang=xx").then().body(containsString("Send link"));
        assertThat(given().get("/view/login?lang=xx").cookies()).doesNotContainKey("cohiradia_lang");
    }

    @Test
    void switchKeepsTheRestOfTheUrl() {
        given().urlEncodingEnabled(false).get("/view/login?next=%2Fview%2Fstats&lang=de").then()
                .body(containsString("href=\"/view/login?next=%2Fview%2Fstats&amp;lang=en\""));
        form().formParam("token", "x").post("/view/login/confirm").then().statusCode(400)
                .body(containsString("href=\"/view/login?lang=de\""));
    }

    @Test
    void navigationFollowsLanguageAndRole() {
        given().get("/view/login?lang=de").then().body(containsString("href=\"https://www.cohiradia.org/de/archiv/\">Archiv<"))
                .body(not(containsString("/view/logout")));
        long id = users.save(UUID.randomUUID() + "@example.org", "Hans <b>", false, Language.EN, "test").id();
        given().cookie(SignedIn.COOKIE, SignedIn.session(id)).get("/view/recordings/").then()
                .body(containsString("https://www.cohiradia.org/en/archiv/")).body(containsString("/view/logout"))
                .body(containsString("Hans &lt;b&gt;")).body(not(containsString("/view/stats")));
        admin().get("/view/recordings/").then().body(containsString("/view/stats")).body(containsString("/view/admin/users"));
    }

    @Test
    void loginRedirectTakesTheLanguageAlong() {
        given().header("Accept", "text/html").redirects().follow(false).get("/view/recordings/100?lang=de").then()
                .statusCode(303).header("Location", "/view/login?next=%2Fview%2Frecordings%2F100&lang=de");
    }

    @Test
    void mailsFollowTheLanguageOfTheApplicantAndTheAdmin() {
        var email = UUID.randomUUID() + "@example.org";
        users.signedIn(1, Language.EN);
        form().header("Accept-Language", "de").formParam("name", "Eva").formParam("email", email)
                .formParam("reason", "Archiv").post("/view/access").then().body(containsString("Postfach"));
        var mail = mailbox.getMailsSentTo(email).get(0);
        assertThat(mail.getSubject()).isEqualTo("Cohiradia: Zugangsantrag bestätigen");
        assertThat(mail.getText()).startsWith("Guten Tag\n\nMit dieser").contains("24 Stunden gültig").doesNotContain("Hello");

        var token = Pattern.compile("token=([0-9a-f]+)").matcher(mail.getText());
        assertThat(token.find()).isTrue();
        form().formParam("token", token.group(1)).post("/view/access/confirm").then().statusCode(200);
        assertThat(mailbox.getMailsSentTo(TestDataResource.ADMIN_EMAIL).get(0).getText()).startsWith("Hello\n\nThere is a new");

        mailbox.clear();
        long id = requests.all().stream().filter(r -> r.email().equals(email)).findFirst().orElseThrow().id();
        admin().header("Origin", ORIGIN).contentType("application/json").body("{\"approve\":true}")
                .post("/api/admin/access-requests/" + id + "/decision").then().statusCode(200);
        assertThat(mailbox.getMailsSentTo(email).get(0).getText()).startsWith("Guten Tag\n\nSie haben jetzt Zugang");
        assertThat(users.find(email).orElseThrow().language()).isEqualTo(Language.DE);
    }

    @Test
    void bothMessageFilesHaveTheSameKeys() throws IOException {
        assertThat(messages("de").stringPropertyNames()).isEqualTo(messages("en").stringPropertyNames());
    }

    private static Properties messages(String language) throws IOException {
        var properties = new Properties();
        try (var in = LanguageTest.class.getResourceAsStream("/messages/msg_" + language + ".properties")) {
            properties.load(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
        return properties;
    }

    private static RequestSpecification admin() {
        return given().cookie(SignedIn.COOKIE, SignedIn.session(1));
    }

    private static RequestSpecification form() {
        return given().contentType("application/x-www-form-urlencoded").header("Origin", ORIGIN);
    }
}
