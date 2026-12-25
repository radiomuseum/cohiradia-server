package org.radiomuseum.cohiradia.server.auth.store;

import io.quarkus.logging.Log;
import io.quarkus.runtime.Startup;
import io.quarkus.scheduler.Scheduled;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.radiomuseum.cohiradia.server.ApplicationConfiguration;
import org.radiomuseum.cohiradia.server.auth.store.AccessRequest.Status;
import org.radiomuseum.cohiradia.server.i18n.Language;
import org.sqlite.SQLiteDataSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * SQLite persistence for users, access requests, one-time tokens and the generated signing key.
 * All database access is serialized on this bean (single connection, tiny load). Users are mirrored
 * in memory because {@link #findUser(long)} runs for every request on the event loop.
 */
@Startup
@ApplicationScoped
public class AuthRepository {

    private static final Pattern EMAIL = Pattern.compile("[^\\s@<>\",;:\\\\]+@[^\\s@<>\",;:\\\\]+\\.[^\\s@<>\",;:\\\\]+");

    static final Duration KEEP_REJECTED = Duration.ofDays(90);
    static final Duration KEEP_UNVERIFIED = Duration.ofDays(7);

    /** What a one-time token is good for: the subject is a user id or an access request id. */
    public enum Purpose { LOGIN, VERIFY_REQUEST }

    public record Token(long subject, String next) {
    }

    /** Thrown when a change would leave the system without an active admin. */
    public static class LastAdminException extends RuntimeException {
    }

    /** Stands in for the person who created a user: the configuration, see rmorg.auth.initial-admin. */
    public static final String CREATED_BY_SETUP = "initial-admin";

    @Inject
    ApplicationConfiguration config;

    private final Map<Long, User> users = new ConcurrentHashMap<>();
    private Connection connection;

    @PostConstruct
    synchronized void init() {
        connection = open(config.authDb().getAbsoluteFile().toPath());
        createTables();
        addLastSignIn();
        loadUsers();
        ensureInitialAdmin();
        purge();
    }

    private static Connection open(Path file) {
        try {
            createPrivateFile(file);
            // Not via DriverManager: it cannot see the driver after a restart in dev mode.
            var dataSource = new SQLiteDataSource();
            dataSource.setUrl("jdbc:sqlite:" + file);
            return dataSource.getConnection();
        } catch (IOException | SQLException e) {
            throw new IllegalStateException("Cannot open auth database " + file, e);
        }
    }

    /** Creates the file if needed; only its owner may read it. */
    private static void createPrivateFile(Path file) throws IOException {
        Files.createDirectories(file.getParent());
        if (!Files.exists(file)) {
            Files.createFile(file);
        }
        if (Files.getFileStore(file).supportsFileAttributeView("posix")) {
            Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
        }
    }

    private void createTables() {
        update("""
                CREATE TABLE IF NOT EXISTS users (
                  id INTEGER PRIMARY KEY AUTOINCREMENT, email TEXT NOT NULL UNIQUE, name TEXT NOT NULL,
                  admin INTEGER NOT NULL, active INTEGER NOT NULL, language TEXT NOT NULL,
                  created_at TEXT NOT NULL, created_by TEXT NOT NULL)""");
        update("""
                CREATE TABLE IF NOT EXISTS access_requests (
                  id INTEGER PRIMARY KEY AUTOINCREMENT, email TEXT NOT NULL, name TEXT NOT NULL,
                  reason TEXT NOT NULL, status TEXT NOT NULL, language TEXT NOT NULL, created_at TEXT NOT NULL,
                  decided_at TEXT, decided_by TEXT, comment TEXT)""");
        update("""
                CREATE TABLE IF NOT EXISTS tokens (
                  hash TEXT PRIMARY KEY, purpose TEXT NOT NULL, subject INTEGER NOT NULL,
                  next TEXT, expires_at INTEGER NOT NULL)""");
        update("CREATE TABLE IF NOT EXISTS settings (name TEXT PRIMARY KEY, value TEXT NOT NULL)");
    }

    /** Databases created before this column existed: their users may have signed in, so it is unknown. */
    private void addLastSignIn() {
        if (query("SELECT 1 FROM pragma_table_info('users') WHERE name = 'last_sign_in'", row -> 1).isEmpty()) {
            boolean existingUsers = !query("SELECT 1 FROM users LIMIT 1", row -> 1).isEmpty();
            update("ALTER TABLE users ADD COLUMN last_sign_in TEXT");
            if (existingUsers) {
                update("UPDATE users SET last_sign_in = ''");
            }
        }
    }

    private void loadUsers() {
        query("SELECT * FROM users", AuthRepository::toUser).forEach(user -> users.put(user.id(), user));
    }

    @PreDestroy
    synchronized void close() throws SQLException {
        connection.close();
    }

    private void ensureInitialAdmin() {
        if (users.values().stream().anyMatch(User::activeAdmin)) {
            return;
        }
        var email = config.initialAdmin().map(AuthRepository::normalize).orElse("");
        if (email.isEmpty()) {
            Log.warn("No active admin exists. Set rmorg.auth.initial-admin to create one.");
            return;
        }
        saveUser(email, email, true, Language.DE, CREATED_BY_SETUP);
        Log.info("Created the initial admin from rmorg.auth.initial-admin.");
    }

    public static String normalize(String email) {
        return email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
    }

    // ---------- Users ----------

    public static boolean isValidEmail(String email) {
        var normalized = normalize(email);
        return normalized.length() <= 254 && EMAIL.matcher(normalized).matches();
    }

    public Optional<User> findUser(long id) {
        return Optional.ofNullable(users.get(id));
    }

    public Optional<User> findUser(String email) {
        var normalized = normalize(email);
        return users.values().stream().filter(user -> user.email().equals(normalized)).findFirst();
    }

    public Optional<User> findActiveUser(long id) {
        return findUser(id).filter(User::active);
    }

    public Optional<User> findActiveUser(String email) {
        return findUser(email).filter(User::active);
    }

    public List<User> users() {
        return users.values().stream().sorted(Comparator.comparing(User::email)).toList();
    }

    public List<User> activeAdmins() {
        return users().stream().filter(User::activeAdmin).toList();
    }

    /** Creates the user, or reactivates an existing one; never takes admin rights away. */
    public synchronized User saveUser(String email, String name, boolean admin, Language language, String by) {
        update("""
                INSERT INTO users (email, name, admin, active, language, created_at, created_by) VALUES (?, ?, ?, 1, ?, ?, ?)
                ON CONFLICT (email) DO UPDATE SET active = 1, admin = max(admin, excluded.admin),
                  language = excluded.language""",
                normalize(email), name, admin ? 1 : 0, language.code(), Instant.now().toString(), by);
        return query("SELECT id FROM users WHERE email = ?", row -> reload(row.getLong(1)), normalize(email)).get(0);
    }

    /** What an admin can change about a user; null keeps the current value. */
    public record UserChange(Boolean active, Boolean admin, String name, Language language) {

        /** The change with every null replaced by the current value. */
        private UserChange completedFrom(User user) {
            return new UserChange(active == null ? user.active() : active, admin == null ? user.admin() : admin,
                    name == null ? user.name() : name, language == null ? user.language() : language);
        }
    }

    public synchronized Optional<User> changeUser(long id, UserChange change) {
        var user = users.get(id);
        if (user == null) {
            return Optional.empty();
        }
        var changed = change.completedFrom(user);
        boolean losesAdmin = user.activeAdmin() && !(changed.active() && changed.admin());
        if (losesAdmin) {
            requireAnotherAdmin();
        }
        update("UPDATE users SET active = ?, admin = ?, name = ?, language = ? WHERE id = ?",
                changed.active() ? 1 : 0, changed.admin() ? 1 : 0, changed.name(), changed.language().code(), id);
        return Optional.of(reload(id));
    }

    /**
     * Deletes the user with all access requests of the address and the unused links in mails. Ids are
     * never assigned again, so old sessions and download links cannot pass to another user.
     */
    public synchronized Optional<User> deleteUser(long id) {
        var user = users.get(id);
        if (user == null) {
            return Optional.empty();
        }
        if (user.activeAdmin()) {
            requireAnotherAdmin();
        }
        inTransaction(() -> deleteRows(user));
        users.remove(id);
        return Optional.of(user);
    }

    private void deleteRows(User user) {
        update("DELETE FROM tokens WHERE purpose = ? AND subject = ?", Purpose.LOGIN.name(), user.id());
        update("DELETE FROM tokens WHERE purpose = ? AND subject IN (SELECT id FROM access_requests WHERE email = ?)",
                Purpose.VERIFY_REQUEST.name(), user.email());
        update("DELETE FROM access_requests WHERE email = ?", user.email());
        update("DELETE FROM users WHERE id = ?", user.id());
    }

    private void requireAnotherAdmin() {
        if (activeAdmins().size() == 1) {
            throw new LastAdminException();
        }
    }

    /** Remembers the time, and the language for mails to the user. */
    public synchronized void signedIn(long id, Language language) {
        update("UPDATE users SET last_sign_in = ?, language = ? WHERE id = ?", Instant.now().toString(), language.code(), id);
        reload(id);
    }

    private User reload(long id) {
        var user = query("SELECT * FROM users WHERE id = ?", AuthRepository::toUser, id).get(0);
        users.put(id, user);
        return user;
    }

    // ---------- Access requests ----------

    /** Stores an unverified request, replacing an earlier unverified one of the same address. */
    public synchronized long addRequest(String email, String name, String reason, Language language) {
        var normalized = normalize(email);
        update("DELETE FROM access_requests WHERE email = ? AND status = ?", normalized, Status.UNVERIFIED.name());
        update("INSERT INTO access_requests (email, name, reason, status, language, created_at) VALUES (?, ?, ?, ?, ?, ?)",
                normalized, name, reason, Status.UNVERIFIED.name(), language.code(), Instant.now().toString());
        return query("SELECT last_insert_rowid()", row -> row.getLong(1)).get(0);
    }

    public synchronized boolean hasPendingRequest(String email) {
        return !query("SELECT id FROM access_requests WHERE email = ? AND status = ?", row -> row.getLong(1),
                normalize(email), Status.PENDING.name()).isEmpty();
    }

    /** Moves an unverified request to pending; empty when it is gone or already verified. */
    public synchronized Optional<AccessRequest> verifyRequest(long id) {
        int changed = update("UPDATE access_requests SET status = ? WHERE id = ? AND status = ?",
                Status.PENDING.name(), id, Status.UNVERIFIED.name());
        return changed == 0 ? Optional.empty() : findRequest(id);
    }

    /** Decides a pending request once; approving also creates the user. Empty when not pending. */
    public synchronized Optional<AccessRequest> decide(long id, boolean approve, String by, String comment) {
        int changed = update("""
                UPDATE access_requests SET status = ?, decided_at = ?, decided_by = ?, comment = ?
                WHERE id = ? AND status = ?""",
                (approve ? Status.APPROVED : Status.REJECTED).name(), Instant.now().toString(), by, comment,
                id, Status.PENDING.name());
        if (changed == 0) {
            return Optional.empty();
        }
        var request = findRequest(id);
        if (approve) {
            request.ifPresent(r -> saveUser(r.email(), r.name(), false, r.language(), by));
        }
        return request;
    }

    /** Requests waiting for a decision. */
    public synchronized int pendingRequests() {
        return query("SELECT count(*) FROM access_requests WHERE status = ?", row -> row.getInt(1),
                Status.PENDING.name()).get(0);
    }

    /** All confirmed requests, newest first. */
    public synchronized List<AccessRequest> requests() {
        return query("SELECT * FROM access_requests WHERE status <> ? ORDER BY id DESC",
                AuthRepository::toRequest, Status.UNVERIFIED.name());
    }

    private Optional<AccessRequest> findRequest(long id) {
        return query("SELECT * FROM access_requests WHERE id = ?", AuthRepository::toRequest, id)
                .stream().findFirst();
    }

    // ---------- One-time tokens (only hashes are stored) ----------

    public synchronized void addToken(String hash, Purpose purpose, long subject, String next, Instant expiresAt) {
        update("INSERT INTO tokens (hash, purpose, subject, next, expires_at) VALUES (?, ?, ?, ?, ?)",
                hash, purpose.name(), subject, next, expiresAt.getEpochSecond());
    }

    /** Redeems a token: it is deleted, so a second call with the same hash returns empty. */
    public synchronized Optional<Token> takeToken(String hash, Purpose purpose) {
        return query("DELETE FROM tokens WHERE hash = ? AND purpose = ? AND expires_at > ? RETURNING subject, next",
                row -> new Token(row.getLong(1), row.getString(2)),
                hash, purpose.name(), Instant.now().getEpochSecond()).stream().findFirst();
    }

    // ---------- Settings and housekeeping ----------

    /** Returns the stored setting, storing the given value first if there is none yet. */
    public synchronized String settingOrStore(String name, String value) {
        update("INSERT OR IGNORE INTO settings (name, value) VALUES (?, ?)", name, value);
        return query("SELECT value FROM settings WHERE name = ?", row -> row.getString(1), name).get(0);
    }

    /** Deletes expired tokens and the personal data of rejected and never confirmed requests. */
    @Scheduled(every = "24h", delayed = "1h")
    synchronized void purge() {
        var now = Instant.now();
        update("DELETE FROM tokens WHERE expires_at <= ?", now.getEpochSecond());
        update("DELETE FROM access_requests WHERE status = ? AND decided_at < ?",
                Status.REJECTED.name(), now.minus(KEEP_REJECTED).toString());
        update("DELETE FROM access_requests WHERE status = ? AND created_at < ?",
                Status.UNVERIFIED.name(), now.minus(KEEP_UNVERIFIED).toString());
    }

    /** Reads from the database file; throws when that fails. */
    public synchronized boolean isAvailable() {
        return query("SELECT count(*) FROM users", row -> row.getInt(1)).get(0) > 0 || users.isEmpty();
    }

    // ---------- JDBC plumbing ----------

    private interface RowMapper<T> {
        T map(ResultSet row) throws SQLException;
    }

    /** All changes or none. */
    private void inTransaction(Runnable changes) {
        try {
            connection.setAutoCommit(false);
            try {
                changes.run();
                connection.commit();
            } catch (SQLException | RuntimeException e) {
                connection.rollback();
                throw e;
            } finally {
                connection.setAutoCommit(true);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Auth database transaction failed", e);
        }
    }

    private int update(String sql, Object... parameters) {
        try (var statement = connection.prepareStatement(sql)) {
            bind(statement, parameters);
            return statement.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("Auth database update failed", e);
        }
    }

    private <T> List<T> query(String sql, RowMapper<T> mapper, Object... parameters) {
        try (var statement = connection.prepareStatement(sql)) {
            bind(statement, parameters);
            var result = new ArrayList<T>();
            try (var rows = statement.executeQuery()) {
                while (rows.next()) {
                    result.add(mapper.map(rows));
                }
            }
            return result;
        } catch (SQLException e) {
            throw new IllegalStateException("Auth database query failed", e);
        }
    }

    private static void bind(PreparedStatement statement, Object... parameters) throws SQLException {
        for (int i = 0; i < parameters.length; i++) {
            statement.setObject(i + 1, parameters[i]);
        }
    }

    private static Language language(ResultSet row) throws SQLException {
        return Language.of(row.getString("language")).orElse(Language.EN);
    }

    private static User toUser(ResultSet row) throws SQLException {
        return new User(row.getLong("id"), row.getString("email"), row.getString("name"),
                row.getInt("admin") == 1, row.getInt("active") == 1, language(row),
                row.getString("created_at"), row.getString("created_by"), row.getString("last_sign_in"));
    }

    private static AccessRequest toRequest(ResultSet row) throws SQLException {
        return new AccessRequest(row.getLong("id"), row.getString("email"), row.getString("name"),
                row.getString("reason"), Status.valueOf(row.getString("status")), language(row), row.getString("created_at"),
                row.getString("decided_at"), row.getString("decided_by"), row.getString("comment"));
    }
}
