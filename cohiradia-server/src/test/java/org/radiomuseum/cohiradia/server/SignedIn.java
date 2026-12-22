package org.radiomuseum.cohiradia.server;

import io.restassured.RestAssured;
import io.restassured.builder.RequestSpecBuilder;
import lombok.SneakyThrows;
import org.junit.jupiter.api.extension.AfterEachCallback;
import org.junit.jupiter.api.extension.BeforeEachCallback;
import org.junit.jupiter.api.extension.ExtensionContext;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HexFormat;

/** Runs every request of a test class with the session of the initial admin. */
public class SignedIn implements BeforeEachCallback, AfterEachCallback {

    public static final String COOKIE = "cohiradia_session";

    @Override
    public void beforeEach(ExtensionContext context) {
        RestAssured.requestSpecification = new RequestSpecBuilder().addCookie(COOKIE, session(1)).build();
    }

    @Override
    public void afterEach(ExtensionContext context) {
        RestAssured.requestSpecification = null;
    }

    public static String session(long userId) {
        long expires = Instant.now().getEpochSecond() + 3600;
        return userId + "." + expires + ".magic-link." + sign("session|" + userId + "|" + expires + "|magic-link");
    }

    /** Signed independently of the server code, so a change of the format breaks the tests. */
    @SneakyThrows
    public static String sign(String text) {
        var mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(TestDataResource.AUTH_SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal(text.getBytes(StandardCharsets.UTF_8)));
    }
}
