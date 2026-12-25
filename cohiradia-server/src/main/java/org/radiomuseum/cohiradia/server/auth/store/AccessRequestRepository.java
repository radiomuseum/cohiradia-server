package org.radiomuseum.cohiradia.server.auth.store;

import io.quarkus.runtime.Startup;
import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.radiomuseum.cohiradia.server.auth.store.AccessRequest.Status;
import org.radiomuseum.cohiradia.server.i18n.Language;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** Access requests, from the unconfirmed form to the decision. */
@ApplicationScoped
public class AccessRequestRepository {

    static final Duration KEEP_REJECTED = Duration.ofDays(90);
    static final Duration KEEP_UNVERIFIED = Duration.ofDays(7);

    @Inject
    AuthDatabase database;

    /** Stores an unverified request, replacing an earlier unverified one of the same address. */
    public long add(String email, String name, String reason, Language language) {
        var normalized = EmailAddress.normalize(email);
        return database.inTransaction(() -> {
            database.update("DELETE FROM access_requests WHERE email = ? AND status = ?", normalized, Status.UNVERIFIED.name());
            return database.query("""
                    INSERT INTO access_requests (email, name, reason, status, language, created_at)
                    VALUES (?, ?, ?, ?, ?, ?) RETURNING id""", row -> row.getLong(1),
                    normalized, name, reason, Status.UNVERIFIED.name(), language.code(), Instant.now().toString()).get(0);
        });
    }

    public boolean hasPending(String email) {
        return !database.query("SELECT id FROM access_requests WHERE email = ? AND status = ?", row -> row.getLong(1),
                EmailAddress.normalize(email), Status.PENDING.name()).isEmpty();
    }

    /** Moves an unverified request to pending; empty when it is gone or already verified. */
    public Optional<AccessRequest> verify(long id) {
        return database.query("UPDATE access_requests SET status = ? WHERE id = ? AND status = ? RETURNING *",
                AccessRequestRepository::toRequest,
                Status.PENDING.name(), id, Status.UNVERIFIED.name()).stream().findFirst();
    }

    /** Decides a pending request once, empty when not pending. Creating the user is up to the caller. */
    public Optional<AccessRequest> decide(long id, boolean approve, String by, String comment) {
        var status = approve ? Status.APPROVED : Status.REJECTED;
        return database.query("""
                UPDATE access_requests SET status = ?, decided_at = ?, decided_by = ?, comment = ?
                WHERE id = ? AND status = ? RETURNING *""", AccessRequestRepository::toRequest,
                status.name(), Instant.now().toString(), by, comment,
                id, Status.PENDING.name()).stream().findFirst();
    }

    /** Number of requests waiting for a decision. */
    public int pendingCount() {
        return database.query("SELECT count(*) FROM access_requests WHERE status = ?", row -> row.getInt(1),
                Status.PENDING.name()).get(0);
    }

    /** All confirmed requests, newest first. */
    public List<AccessRequest> all() {
        return database.query("SELECT * FROM access_requests WHERE status <> ? ORDER BY id DESC",
                AccessRequestRepository::toRequest, Status.UNVERIFIED.name());
    }

    /** Deletes the requests of an address in every state and returns their ids. */
    public List<Long> deleteAll(String email) {
        return database.query("DELETE FROM access_requests WHERE email = ? RETURNING id", row -> row.getLong(1),
                EmailAddress.normalize(email));
    }

    /** Deletes the personal data of rejected and never confirmed requests. */
    @Startup
    @Scheduled(every = "24h", delayed = "1h")
    void deleteOutdated() {
        var now = Instant.now();
        database.update("DELETE FROM access_requests WHERE status = ? AND decided_at < ?",
                Status.REJECTED.name(), now.minus(KEEP_REJECTED).toString());
        database.update("DELETE FROM access_requests WHERE status = ? AND created_at < ?",
                Status.UNVERIFIED.name(), now.minus(KEEP_UNVERIFIED).toString());
    }

    private static AccessRequest toRequest(ResultSet row) throws SQLException {
        return new AccessRequest(row.getLong("id"), row.getString("email"), row.getString("name"),
                row.getString("reason"), Status.valueOf(row.getString("status")), AuthDatabase.language(row), row.getString("created_at"),
                row.getString("decided_at"), row.getString("decided_by"), row.getString("comment"));
    }
}
