package org.radiomuseum.cohiradia.server;

import io.quarkus.test.common.QuarkusTestResourceLifecycleManager;
import lombok.SneakyThrows;
import org.apache.commons.io.FileUtils;
import org.radiomuseum.cohiradia.meta.utils.FileChecksums;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Random;

/**
 * Boots the application against synthetic test data in a temp directory: recording 100 with two
 * 1000-byte parts (checksums indexed — ready for the virtual zip download), recording 200 with one
 * part but WITHOUT checksums (exercises the not-indexed path and the async indexer), and a
 * download-stats log seeded with fixed events for the time-bucket assertions. The part bytes are
 * generated with a fixed seed so content assertions are stable.
 */
public class TestDataResource implements QuarkusTestResourceLifecycleManager {

    public static final int RECORDING_ID = 100;
    public static final int UNINDEXED_RECORDING_ID = 200;
    public static final int PART_SIZE = 1000;
    /** Shared secret expected by the /api/admin endpoints in tests. */
    public static final String ADMIN_TOKEN = "test-admin-token";
    /** Signing key and initial admin (user id 1) of the auth database created for each boot. */
    public static final String AUTH_SECRET = "test-auth-secret";
    public static final String ADMIN_EMAIL = "admin@example.org";
    /** RFCorder header bytes stripped from each part by the dat endpoint. */
    public static final int DAT_HEADER_BYTES = 216;

    /** Set in {@link #start()}; tests read the source part files and the stats log through these. */
    public static Path part0;
    public static Path part1;
    public static Path statsLog;
    public static Path unindexedDescriptorDir;
    public static Path unindexedDataDir;

    private Path root;

    @Override
    @SneakyThrows
    public Map<String, String> start() {
        root = Files.createTempDirectory("cohiradia-test");
        var meta = Files.createDirectories(root.resolve("meta"));
        var desc = Files.createDirectories(root.resolve("desc/rec100"));
        var desc200 = Files.createDirectories(root.resolve("desc/rec200"));
        var data = Files.createDirectories(root.resolve("data"));
        var data200 = Files.createDirectories(root.resolve("data200"));
        var store = Files.createDirectories(root.resolve("store"));

        var random = new Random(4711);
        part0 = writeRandomFile(data.resolve("part0.wav"), random);
        part1 = writeRandomFile(data.resolve("part1.wav"), random);
        var checksums0 = FileChecksums.compute(part0);
        var checksums1 = FileChecksums.compute(part1);

        Files.writeString(desc.resolve("descriptor.yaml"), """
                id: %d
                name: "TESTREC"
                center-frequency: 1000000
                sample-rate: 2000000
                base-path: "%s"
                parts:
                  - name: "part0.wav"
                    size: %d
                    duration: 1000
                    crc32: "%s"
                    sha256: "%s"
                    mtime-epoch-ms: %d
                    file-size-bytes: %d
                  - name: "part1.wav"
                    size: %d
                    duration: 1000
                    crc32: "%s"
                    sha256: "%s"
                    mtime-epoch-ms: %d
                    file-size-bytes: %d
                """.formatted(RECORDING_ID, data,
                PART_SIZE, checksums0.crc32(), checksums0.sha256(), part0.toFile().lastModified(), PART_SIZE,
                PART_SIZE, checksums1.crc32(), checksums1.sha256(), part1.toFile().lastModified(), PART_SIZE));

        // Minimal metadata for recording 100 so the detail view (title, PathUtil) renders in tests.
        Files.writeString(meta.resolve("recording100.yaml"), """
                id: %d
                uri: recording100.dat
                recording-date: 2025-05-01T10:00:00+01:00
                duration: 1
                band: MW
                frequency-unit: kHz
                frequency-low: 100.0
                frequency-high: 200.0
                encoding: int16
                center-frequency: 128.2
                bandwidth: 200.0
                content: "Test Recording 100"
                """.formatted(RECORDING_ID));

        writeRandomFile(data200.resolve("only.wav"), random);
        unindexedDescriptorDir = desc200;
        unindexedDataDir = data200;
        resetUnindexedRecording();

        // Fixed events: 2025-10 stays empty (gap filling) and the last-of-October UTC event must
        // land in November/W44 when bucketed in Europe/Zurich.
        statsLog = root.resolve("download-stats.jsonl");
        Files.writeString(statsLog, """
                {"timestamp":"2025-08-15T10:00:00+02:00","id":1,"format":"zip","part":-1,"bytes":1000}
                {"timestamp":"2025-09-02T10:00:00+02:00","id":1,"format":"dat","part":-1,"bytes":2000}
                {"timestamp":"2025-09-10T10:00:00+02:00","id":2,"format":"wav","part":0,"bytes":3000}
                {"timestamp":"2025-10-31T23:30:00Z","id":2,"format":"zip","part":-1,"bytes":4000}
                {"timestamp":"2025-11-05T09:00:00+01:00","id":1,"format":"zip","part":-1,"bytes":5000}
                """);

        return Map.of(
                "rmorg.meta.base", meta.toString(),
                "rmorg.descriptor.base", desc.getParent().toString(),
                "rmorg.storage.base", store.toString(),
                "rmorg.stats.log", statsLog.toString(),
                "rmorg.admin.token", ADMIN_TOKEN,
                "rmorg.auth.db", root.resolve("auth.db").toString(),
                "rmorg.auth.secret", AUTH_SECRET,
                "rmorg.auth.initial-admin", ADMIN_EMAIL);
    }

    /**
     * (Re-)writes recording 200 as NOT indexed: descriptor without checksum fields, no torrent.
     * Tests that need the unindexed state call this (plus a cache reload) so they stay independent
     * of whether another test already ran the indexer — the indexer touches all recordings.
     */
    @SneakyThrows
    public static void resetUnindexedRecording() {
        Files.writeString(unindexedDescriptorDir.resolve("descriptor.yaml"), """
                id: %d
                name: "UNINDEXED"
                center-frequency: 1000000
                sample-rate: 2000000
                base-path: "%s"
                parts:
                  - name: "only.wav"
                    size: %d
                    duration: 1000
                """.formatted(UNINDEXED_RECORDING_ID, unindexedDataDir, PART_SIZE));
        Files.deleteIfExists(unindexedDescriptorDir.resolve("recording.torrent"));
    }

    @SneakyThrows
    private static Path writeRandomFile(Path path, Random random) {
        var bytes = new byte[PART_SIZE];
        random.nextBytes(bytes);
        return Files.write(path, bytes);
    }

    @Override
    @SneakyThrows
    public void stop() {
        if (root != null) {
            FileUtils.deleteDirectory(root.toFile());
        }
    }
}
