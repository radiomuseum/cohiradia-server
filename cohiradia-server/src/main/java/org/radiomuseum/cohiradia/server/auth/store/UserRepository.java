package org.radiomuseum.cohiradia.server.auth.store;

import io.quarkus.logging.Log;
import io.quarkus.runtime.Startup;
import jakarta.annotation.PostConstruct;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.radiomuseum.cohiradia.server.ApplicationConfiguration;
import org.radiomuseum.cohiradia.server.i18n.Language;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The accounts. They are mirrored in memory because {@link #findActive(long)} runs for every request on
 * the event loop. Changes reach the copy only once they are committed.
 */
@Startup
@ApplicationScoped
public class UserRepository {

    /** Thrown when a change would leave the system without an active admin. */
    public static class LastAdminException extends RuntimeException {
    }

    /** Stands in for the person who created a user: the configuration, see rmorg.auth.initial-admin. */
    public static final String CREATED_BY_SETUP = "initial-admin";

    /** What an admin can change about a user; null keeps the current value. */
    public record UserChange(Boolean active, Boolean admin, String name, Language language) {

        /** The change with every null replaced by the current value. */
        private UserChange completedFrom(User user) {
            return new UserChange(active == null ? user.active() : active, admin == null ? user.admin() : admin,
                    name == null ? user.name() : name, language == null ? user.language() : language);
        }
    }

    @Inject
    ApplicationConfiguration config;

    @Inject
    AuthDatabase database;

    private final Map<Long, User> users = new ConcurrentHashMap<>();

    @PostConstruct
    void init() {
        database.query("SELECT * FROM users", UserRepository::toUser).forEach(user -> users.put(user.id(), user));
        ensureInitialAdmin();
    }

    public Optional<User> find(long id) {
        return Optional.ofNullable(users.get(id));
    }

    public Optional<User> find(String email) {
        var normalized = EmailAddress.normalize(email);
        return users.values().stream().filter(user -> user.email().equals(normalized)).findFirst();
    }

    public Optional<User> findActive(long id) {
        return find(id).filter(User::active);
    }

    public Optional<User> findActive(String email) {
        return find(email).filter(User::active);
    }

    public List<User> all() {
        return users.values().stream().sorted(Comparator.comparing(User::email)).toList();
    }

    public List<User> activeAdmins() {
        return all().stream().filter(User::activeAdmin).toList();
    }

    /** Creates the user, or reactivates an existing one; never takes admin rights away. */
    public User save(String email, String name, boolean admin, Language language, String by) {
        return database.inTransaction(() -> mirror(database.query("""
                INSERT INTO users (email, name, admin, active, language, created_at, created_by) VALUES (?, ?, ?, 1, ?, ?, ?)
                ON CONFLICT (email) DO UPDATE SET active = 1, admin = max(admin, excluded.admin),
                  language = excluded.language
                RETURNING *""", UserRepository::toUser,
                EmailAddress.normalize(email), name, admin ? 1 : 0, language.code(), Instant.now().toString(), by).get(0)));
    }

    public Optional<User> change(long id, UserChange change) {
        return database.inTransaction(() -> find(id).map(user -> change(user, change.completedFrom(user))));
    }

    private User change(User user, UserChange changed) {
        boolean staysAdmin = changed.active() && changed.admin();
        if (user.activeAdmin() && !staysAdmin) {
            requireAnotherAdmin();
        }
        return mirror(database.query("UPDATE users SET active = ?, admin = ?, name = ?, language = ? WHERE id = ? RETURNING *",
                UserRepository::toUser, changed.active() ? 1 : 0, changed.admin() ? 1 : 0, changed.name(),
                changed.language().code(), user.id()).get(0));
    }

    /**
     * Deletes the account only; the caller takes care of its requests and tokens. Ids are never assigned
     * again, so old sessions and download links cannot pass to another user.
     */
    public Optional<User> delete(long id) {
        return database.inTransaction(() -> {
            var user = find(id);
            user.ifPresent(this::delete);
            return user;
        });
    }

    private void delete(User user) {
        if (user.activeAdmin()) {
            requireAnotherAdmin();
        }
        database.update("DELETE FROM users WHERE id = ?", user.id());
        database.afterCommit(() -> users.remove(user.id()));
    }

    /** Remembers the time, and the language for mails to the user. */
    public void signedIn(long id, Language language) {
        database.inTransaction(() -> mirror(database.query(
                "UPDATE users SET last_sign_in = ?, language = ? WHERE id = ? RETURNING *", UserRepository::toUser,
                Instant.now().toString(), language.code(), id).get(0)));
    }

    /** Reads from the database file; throws when that fails. */
    public boolean isAvailable() {
        return database.query("SELECT count(*) FROM users", row -> row.getInt(1)).get(0) > 0 || users.isEmpty();
    }

    private void ensureInitialAdmin() {
        if (!activeAdmins().isEmpty()) {
            return;
        }
        var email = config.initialAdmin().map(EmailAddress::normalize).orElse("");
        if (email.isEmpty()) {
            Log.warn("No active admin exists. Set rmorg.auth.initial-admin to create one.");
            return;
        }
        save(email, email, true, Language.DE, CREATED_BY_SETUP);
        Log.info("Created the initial admin from rmorg.auth.initial-admin.");
    }

    private void requireAnotherAdmin() {
        if (activeAdmins().size() == 1) {
            throw new LastAdminException();
        }
    }

    private User mirror(User user) {
        database.afterCommit(() -> users.put(user.id(), user));
        return user;
    }

    private static User toUser(ResultSet row) throws SQLException {
        return new User(row.getLong("id"), row.getString("email"), row.getString("name"),
                row.getInt("admin") == 1, row.getInt("active") == 1, AuthDatabase.language(row),
                row.getString("created_at"), row.getString("created_by"), row.getString("last_sign_in"));
    }
}
