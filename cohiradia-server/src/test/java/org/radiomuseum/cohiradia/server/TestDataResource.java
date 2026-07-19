package org.radiomuseum.cohiradia.server;

import io.quarkus.test.common.QuarkusTestResourceLifecycleManager;
import lombok.SneakyThrows;
import org.apache.commons.io.FileUtils;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Random;

/**
 * Boots the application against synthetic test data in a temp directory: one recording (id 100)
 * with two 1000-byte parts and a download-stats log seeded with fixed events for the time-bucket
 * assertions. The part bytes are generated with a fixed seed so content assertions are stable.
 */
public class TestDataResource implements QuarkusTestResourceLifecycleManager {

    public static final int RECORDING_ID = 100;
    public static final int PART_SIZE = 1000;
    /** RFCorder header bytes stripped from each part by the dat endpoint. */
    public static final int DAT_HEADER_BYTES = 216;

    /** Set in {@link #start()}; tests read the source part files and the stats log through these. */
    public static Path part0;
    public static Path part1;
    public static Path statsLog;

    private Path root;

    @Override
    @SneakyThrows
    public Map<String, String> start() {
        root = Files.createTempDirectory("cohiradia-test");
        var meta = Files.createDirectories(root.resolve("meta"));
        var desc = Files.createDirectories(root.resolve("desc/rec100"));
        var data = Files.createDirectories(root.resolve("data"));
        var store = Files.createDirectories(root.resolve("store"));

        var random = new Random(4711);
        part0 = writeRandomFile(data.resolve("part0.wav"), random);
        part1 = writeRandomFile(data.resolve("part1.wav"), random);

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
                  - name: "part1.wav"
                    size: %d
                    duration: 1000
                """.formatted(RECORDING_ID, data, PART_SIZE, PART_SIZE));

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
                "rmorg.stats.log", statsLog.toString());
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
