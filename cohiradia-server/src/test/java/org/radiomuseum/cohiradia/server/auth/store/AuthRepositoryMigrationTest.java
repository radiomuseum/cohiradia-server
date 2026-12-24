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

/** A database from before the column last_sign_in keeps its users. */
class AuthRepositoryMigrationTest {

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

        var repository = open(file);
        assertThat(repository.findUser(7).orElseThrow().lastSignIn()).isEmpty();
        repository.signedIn(7, Language.EN);
        assertThat(repository.saveUser("b@example.org", "B", false, Language.DE, "x").lastSignIn()).isNull();
        repository.close();

        var reopened = open(file);
        assertThat(reopened.findUser(7).orElseThrow().lastSignIn()).startsWith("20");
        assertThat(reopened.users()).hasSize(2);
        reopened.close();
    }

    private static AuthRepository open(File file) {
        var repository = new AuthRepository();
        repository.config = new ApplicationConfiguration() {
            @Override
            public File authDb() {
                return file;
            }

            @Override
            public Optional<String> initialAdmin() {
                return Optional.empty();
            }
        };
        repository.init();
        return repository;
    }
}
