package org.radiomuseum.cohiradia.server.auth.store;

import io.quarkus.runtime.Startup;
import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.time.Instant;
import java.util.Optional;

/** One-time tokens for links in mails; only their hashes are stored. */
@ApplicationScoped
public class TokenRepository {

    /** What a one-time token is good for: the subject is a user id or an access request id. */
    public enum Purpose { LOGIN, VERIFY_REQUEST }

    public record Token(long subject, String next) {
    }

    @Inject
    AuthDatabase database;

    public void add(String hash, Purpose purpose, long subject, String next, Instant expiresAt) {
        database.update("INSERT INTO tokens (hash, purpose, subject, next, expires_at) VALUES (?, ?, ?, ?, ?)",
                hash, purpose.name(), subject, next, expiresAt.getEpochSecond());
    }

    /** Redeems a token: it is deleted, so a second call with the same hash returns empty. */
    public Optional<Token> take(String hash, Purpose purpose) {
        return database.query("DELETE FROM tokens WHERE hash = ? AND purpose = ? AND expires_at > ? RETURNING subject, next",
                row -> new Token(row.getLong(1), row.getString(2)),
                hash, purpose.name(), Instant.now().getEpochSecond()).stream().findFirst();
    }

    public void deleteAll(Purpose purpose, long subject) {
        database.update("DELETE FROM tokens WHERE purpose = ? AND subject = ?", purpose.name(), subject);
    }

    @Startup
    @Scheduled(every = "24h", delayed = "1h")
    void deleteExpired() {
        database.update("DELETE FROM tokens WHERE expires_at <= ?", Instant.now().getEpochSecond());
    }
}
