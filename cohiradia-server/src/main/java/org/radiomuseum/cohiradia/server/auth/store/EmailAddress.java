package org.radiomuseum.cohiradia.server.auth.store;

import java.util.Locale;
import java.util.regex.Pattern;

/** How addresses are compared and stored, and which ones are accepted. */
public final class EmailAddress {

    private static final Pattern EMAIL = Pattern.compile("[^\\s@<>\",;:\\\\]+@[^\\s@<>\",;:\\\\]+\\.[^\\s@<>\",;:\\\\]+");
    private static final int MAX_LENGTH = 254;

    private EmailAddress() {
    }

    public static String normalize(String email) {
        return email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
    }

    public static boolean isValid(String email) {
        var normalized = normalize(email);
        return normalized.length() <= MAX_LENGTH && EMAIL.matcher(normalized).matches();
    }
}
