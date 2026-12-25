package org.radiomuseum.cohiradia.server.auth.store;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.radiomuseum.cohiradia.server.ApplicationConfiguration;
import org.radiomuseum.cohiradia.server.i18n.Language;
import org.sqlite.SQLiteDataSource;

import java.io.File;
import java.nio.file.Path;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Works on database files directly: migration of old ones, and transactions. */
class AuthDatabaseTest {

    @TempDir
    Path directory;

    @Test
    void addsLastSignInToAnExistingDatabase() throws Exception {
        var file = directory.resolve("auth.db").toFile();
        var dataSource = new SQLiteDataSource();
        dataSource.setUrl("jdbc:sqlite:" + file);
        try (var connection = dataSource.getConnection(); var statement = connection.createStatement()) {
            statement.execute("""
                    CREATE TABLE users (
                      id INTEGER PRIMARY KEY AUTOINCREMENT, email TEXT NOT NULL UNIQUE, name TEXT NOT NULL,
                      admin INTEGER NOT NULL, active INTEGER NOT NULL, language TEXT NOT NULL,
                      created_at TEXT NOT NULL, created_by TEXT NOT NULL)""");
            statement.execute("INSERT INTO users VALUES (7, 'a@example.org', 'A', 1, 1, 'de', '2026-01-01T00:00:00Z', 'x')");
        }

        var database = open(file);
        var users = users(database);
        assertThat(users.find(7).orElseThrow().lastSignIn()).isEmpty();
        users.signedIn(7, Language.EN);
        assertThat(users.save("b@example.org", "B", false, Language.DE, "x").lastSignIn()).isNull();
        database.close();

        var reopened = open(file);
        assertThat(users(reopened).find(7).orElseThrow().lastSignIn()).startsWith("20");
        assertThat(users(reopened).all()).hasSize(2);
        reopened.close();
    }

    @Test
    void failedTransactionChangesNeitherTheFileNorTheCopyInMemory() throws Exception {
        var database = open(directory.resolve("auth.db").toFile());
        var users = users(database);
        long id = users.save("a@example.org", "A", false, Language.DE, "x").id();

        assertThatThrownBy(() -> database.inTransaction(() -> {
            users.delete(id);
            users.save("b@example.org", "B", false, Language.DE, "x");
            throw new IllegalArgumentException("stop");
        })).isInstanceOf(IllegalArgumentException.class);

        assertThat(users.all()).extracting(User::id).containsExactly(id);
        assertThat(users(database).all()).extracting(User::id).containsExactly(id);
        users.delete(id);
        assertThat(users(database).all()).isEmpty();
        database.close();
    }

    private static AuthDatabase open(File file) {
        var database = new AuthDatabase();
        database.config = new ApplicationConfiguration() {
            @Override
            public File authDb() {
                return file;
            }

            @Override
            public Optional<String> initialAdmin() {
                return Optional.empty();
            }
        };
        database.init();
        return database;
    }

    /** Reads the accounts anew from the database. */
    private static UserRepository users(AuthDatabase database) {
        var users = new UserRepository();
        users.config = database.config;
        users.database = database;
        users.init();
        return users;
    }
}
