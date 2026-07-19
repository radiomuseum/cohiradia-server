package org.radiomuseum.cohiradia.cli;

import com.github.tomaslanger.chalk.Chalk;
import org.radiomuseum.cohiradia.meta.sdruno.SdrUnoHeaders;
import org.radiomuseum.cohiradia.meta.wav.HeaderUtils;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Parameters;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributeView;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.regex.Pattern;

/**
 * Repairs corrupt auxi start/stop times (zeroed or invalid SYSTEMTIME — real archive files exist
 * with day = 0, which used to crash every tool). The true start time is reconstructed from the
 * SDRuno filename timestamp ({@code _yyyyMMdd_HHmmssZ_}), the stop time from start + payload
 * duration (data bytes / 4 per IQ frame / sample rate). The patch is surgical (only the 32 time
 * bytes) and file timestamps are preserved.
 */
@Command(name = "sdruno-repair-times", mixinStandardHelpOptions = true, version = "1.0",
        description = "Repair corrupt auxi start/stop times from the filename timestamp.")
class SDRUnoRepairTimesCommand implements Callable<Integer> {

    private static final Pattern FILENAME_TIMESTAMP = Pattern.compile("_(\\d{8})_(\\d{6})Z_");
    private static final DateTimeFormatter TIMESTAMP = DateTimeFormatter.ofPattern("yyyyMMdd HHmmss");

    @Parameters(index = "0", description = "The SDRUno directory.")
    private File directory;

    @CommandLine.Option(
            names = "--dry-run",
            description = "Nur prüfen und melden, nichts schreiben."
    )
    private boolean dryRun;

    @CommandLine.Option(
            names = "--recursive",
            description = "Unterverzeichnisse einbeziehen."
    )
    private boolean recursive;

    @Override
    public Integer call() throws IOException {
        System.out.println();
        System.out.println(Chalk.on("SDRUno Repair Times" + (dryRun ? " (dry run)" : "")).blue().bold().toString());

        if (directory == null || !directory.exists() || !directory.isDirectory()) {
            System.out.println(Chalk.on("SDRUno directory does not exist. Abort.").red().bold().toString());
            return 1;
        }

        int ok = 0;
        int repair = 0;
        int errors = 0;
        for (var file : wavFiles()) {
            try {
                var headers = SdrUnoHeaders.create(file);
                if (headers.auxi().startTime() != null && headers.auxi().stopTime() != null) {
                    ok++;
                    System.out.println(Chalk.on("OK      ").green().toString() + file);
                    continue;
                }

                var start = startTimeFromFilename(file.getName());
                var stop = start.plusNanos(durationMillis(file, headers) * 1_000_000L);
                repair++;
                var label = dryRun ? "REPAIR? " : "REPAIR  ";
                System.out.println(Chalk.on(label).yellow().bold().toString() + file
                        + "  [start=" + start + ", stop=" + stop + "]");
                if (!dryRun) {
                    patchPreservingTimestamps(file, start, stop);
                }
            } catch (RuntimeException | IOException e) {
                errors++;
                System.out.println(Chalk.on("ERROR   ").red().bold().toString() + file + "  " + e.getMessage());
            }
        }

        System.out.println();
        System.out.printf("%d ok, %d %s, %d errors%n", ok, repair, dryRun ? "would repair" : "repaired", errors);
        if (!dryRun && repair > 0) {
            System.out.println(Chalk.on("Hinweis: Datei-Zeitstempel wurden bewahrt. Waren reparierte Dateien "
                    + "bereits checksummen-indexiert, sind deren crc32/sha256 jetzt veraltet und der "
                    + "inkrementelle Indexer erkennt das nicht — betroffene Recordings neu indexieren "
                    + "(crc32-Felder im descriptor.yaml entfernen und index-checksums laufen lassen).").yellow().toString());
        }
        return errors > 0 ? 1 : 0;
    }

    /** Start time from the SDRuno filename timestamp, e.g. {@code ..._20230414_225020Z_237kHz.wav}. */
    private static ZonedDateTime startTimeFromFilename(String name) {
        var matcher = FILENAME_TIMESTAMP.matcher(name);
        if (!matcher.find()) {
            throw new IllegalStateException("filename carries no _yyyyMMdd_HHmmssZ_ timestamp");
        }
        return LocalDateTime.parse(matcher.group(1) + " " + matcher.group(2), TIMESTAMP).atZone(ZoneOffset.UTC);
    }

    /** Duration of the payload: data bytes / 4 (16-bit I+Q per frame) / sample rate. */
    private static long durationMillis(File file, SdrUnoHeaders headers) {
        int sampleRate = headers.fmt().nSamplesPerSec();
        if (sampleRate <= 0) {
            throw new IllegalStateException("invalid sample rate: " + sampleRate);
        }
        long payload = file.length() - SdrUnoHeaders.HEADER_SIZE;
        return payload / 4 * 1000L / sampleRate;
    }

    /** Patches only the 32 time bytes and restores mtime/atime afterwards. */
    private static void patchPreservingTimestamps(File file, ZonedDateTime start, ZonedDateTime stop)
            throws IOException {
        var path = file.toPath();
        var before = Files.readAttributes(path, BasicFileAttributes.class);
        HeaderUtils.patchAuxiTimes(file, start, stop);
        Files.getFileAttributeView(path, BasicFileAttributeView.class)
                .setTimes(before.lastModifiedTime(), before.lastAccessTime(), null);
    }

    private List<File> wavFiles() throws IOException {
        if (!recursive) {
            return Arrays.stream(Objects.requireNonNull(directory.listFiles((dir, name) -> name.endsWith(".wav"))))
                    .sorted()
                    .toList();
        }
        try (var stream = Files.walk(directory.toPath())) {
            return stream
                    .filter(p -> p.getFileName().toString().endsWith(".wav"))
                    .filter(Files::isRegularFile)
                    .map(Path::toFile)
                    .sorted()
                    .toList();
        }
    }
}
