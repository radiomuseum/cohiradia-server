package org.radiomuseum.cohiradia.server.auth.store;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.radiomuseum.cohiradia.server.ApplicationConfiguration;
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
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * The SQLite file behind the repositories of this package: schema, transactions and JDBC. All access is
 * serialized on this bean (single connection, tiny load), so a transaction also excludes other threads.
 */
@ApplicationScoped
public class AuthDatabase {

    interface RowMapper<T> {
        T map(ResultSet row) throws SQLException;
    }

    @Inject
    ApplicationConfiguration config;

    private final List<Runnable> afterCommit = new ArrayList<>();
    private Connection connection;
    private boolean transactionOpen;

    @PostConstruct
    synchronized void init() {
        connection = open(config.authDb().getAbsoluteFile().toPath());
        createTables();
        addLastSignIn();
    }

    @PreDestroy
    synchronized void close() throws SQLException {
        connection.close();
    }

    /** Makes all changes or none. Transactions can be nested, then the outermost one decides. */
    public synchronized <T> T inTransaction(Supplier<T> changes) {
        if (transactionOpen) {
            return changes.get();
        }
        try {
            var result = commit(changes);
            afterCommit.forEach(Runnable::run);
            return result;
        } catch (SQLException e) {
            throw new IllegalStateException("Auth database transaction failed", e);
        } finally {
            afterCommit.clear();
        }
    }

    private <T> T commit(Supplier<T> changes) throws SQLException {
        connection.setAutoCommit(false);
        transactionOpen = true;
        try {
            var result = changes.get();
            connection.commit();
            return result;
        } catch (SQLException | RuntimeException e) {
            connection.rollback();
            throw e;
        } finally {
            transactionOpen = false;
            connection.setAutoCommit(true);
        }
    }

    /** Runs the action once the current transaction is committed, for copies of the data in memory. */
    synchronized void afterCommit(Runnable action) {
        if (transactionOpen) {
            afterCommit.add(action);
        } else {
            action.run();
        }
    }

    synchronized int update(String sql, Object... parameters) {
        try (var statement = connection.prepareStatement(sql)) {
            bind(statement, parameters);
            return statement.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("Auth database update failed", e);
        }
    }

    synchronized <T> List<T> query(String sql, RowMapper<T> mapper, Object... parameters) {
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

    /** Returns the stored setting, storing the given value first if there is none yet. */
    public String settingOrStore(String name, String value) {
        update("INSERT OR IGNORE INTO settings (name, value) VALUES (?, ?)", name, value);
        return query("SELECT value FROM settings WHERE name = ?", row -> row.getString(1), name).get(0);
    }

    static Language language(ResultSet row) throws SQLException {
        return Language.of(row.getString("language")).orElse(Language.EN);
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

    private static void bind(PreparedStatement statement, Object... parameters) throws SQLException {
        for (int i = 0; i < parameters.length; i++) {
            statement.setObject(i + 1, parameters[i]);
        }
    }
}
