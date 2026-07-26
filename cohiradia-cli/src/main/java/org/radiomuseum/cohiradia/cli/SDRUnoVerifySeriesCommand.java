package org.radiomuseum.cohiradia.cli;

import com.github.tomaslanger.chalk.Chalk;
import org.radiomuseum.cohiradia.meta.sdruno.SdrUnoHeaders;
import org.radiomuseum.cohiradia.meta.wav.WavFilename;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Parameters;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.regex.Pattern;

/**
 * Read-only verification of wav recording chains in a directory: every wav must belong to exactly
 * one complete next-filename chain — one head, no dangling references, no cycles, every file
 * reachable — resolved across all wavs of the directory (chained parts do not necessarily share a
 * filename prefix). When files sharing a series prefix and frequency split into several chains,
 * the auxi times decide: seamlessly continuing chains are one broken recording (issue), chains
 * with real time gaps are separate recordings (informational). Every filename timestamp
 * ({@code _yyyyMMdd_HHmmssZ_}) must match the auxi start time in the header (UTC, second
 * precision; skippable via {@code --skip-timestamp-check}). Reports findings per file/chain;
 * exit code 1 when anything is off.
 */
@Command(name = "sdruno-verify-series", mixinStandardHelpOptions = true, version = "1.0",
        description = "Verify wav chains and filename timestamps in a directory.")
class SDRUnoVerifySeriesCommand implements Callable<Integer> {

    private static final Pattern FILENAME_TIMESTAMP = Pattern.compile("_(\\d{8})_(\\d{6})Z_");
    private static final Pattern FREQUENCY = Pattern.compile("_(\\d+kHz)");
    private static final DateTimeFormatter TIMESTAMP = DateTimeFormatter.ofPattern("yyyyMMdd HHmmss");
    /** Chains whose stop/start times lie closer together than this are one broken recording. */
    private static final Duration SEAMLESS_GAP = Duration.ofSeconds(10);

    @Parameters(index = "0", description = "The SDRUno directory.")
    private File directory;

    @CommandLine.Option(
            names = "--recursive",
            description = "Unterverzeichnisse einbeziehen (jedes Verzeichnis wird separat geprüft)."
    )
    private boolean recursive;

    @CommandLine.Option(
            names = "--skip-timestamp-check",
            description = "Prüfung des Filename-Timestamps gegen die Header-Startzeit überspringen."
    )
    private boolean skipTimestampCheck;

    private int issues = 0;

    @Override
    public Integer call() throws IOException {
        System.out.println();
        System.out.println(Chalk.on("SDRUno Verify Series").blue().bold().toString());

        if (directory == null || !directory.exists() || !directory.isDirectory()) {
            System.out.println(Chalk.on("SDRUno directory does not exist. Abort.").red().bold().toString());
            return 1;
        }

        int chains = 0;
        for (var dir : directories()) {
            chains += verifyDirectory(dir);
        }

        System.out.println();
        System.out.printf("%d chains checked, %d issues%n", chains, issues);
        return issues > 0 ? 1 : 0;
    }

    /** Verifies one directory; returns the number of series found in it. */
    private int verifyDirectory(File dir) {
        var wavFiles = Objects.requireNonNull(dir.listFiles((d, name) -> name.endsWith(".wav")));
        if (wavFiles.length == 0) {
            return 0;
        }
        Arrays.sort(wavFiles);

        // Parse all headers once; unreadable files are reported and excluded from chain analysis.
        var headersByName = new HashMap<String, SdrUnoHeaders>();
        for (var file : wavFiles) {
            try {
                headersByName.put(file.getName(), SdrUnoHeaders.create(file));
            } catch (RuntimeException e) {
                issue(dir, file.getName(), "unreadable header: " + e.getMessage());
            }
        }

        if (!skipTimestampCheck) {
            headersByName.forEach((name, headers) -> verifyFilenameTimestamp(dir, name, headers));
        }

        return verifyChains(dir, headersByName);
    }

    /** The filename timestamp must equal the auxi start time (UTC, second precision). */
    private void verifyFilenameTimestamp(File dir, String name, SdrUnoHeaders headers) {
        var matcher = FILENAME_TIMESTAMP.matcher(name);
        if (!matcher.find()) {
            issue(dir, name, "filename carries no _yyyyMMdd_HHmmssZ_ timestamp");
            return;
        }
        var fromName = LocalDateTime.parse(matcher.group(1) + " " + matcher.group(2), TIMESTAMP)
                .atZone(ZoneOffset.UTC).toInstant();
        var startTime = headers.auxi().startTime();
        if (startTime == null) {
            issue(dir, name, "invalid auxi times (run sdruno-repair-times)");
            return;
        }
        var fromHeader = startTime.toInstant().truncatedTo(ChronoUnit.SECONDS);
        if (!fromHeader.equals(fromName)) {
            issue(dir, name, "filename timestamp %s does not match header start time %s".formatted(fromName, fromHeader));
        }
    }

    /**
     * Chain analysis over ALL wav files of the directory: every file must belong to exactly one
     * complete chain — a head (a file no other file references) followed via next-filename until a
     * blank reference, with every reference resolving to an existing file, no cycles, every file
     * reachable. References are resolved directory-wide because chained parts do not necessarily
     * share a filename prefix; the prefix is only used afterwards to detect a series that broke
     * apart into several chains. Returns the number of chains found.
     */
    private int verifyChains(File dir, Map<String, SdrUnoHeaders> headersByName) {
        if (headersByName.isEmpty()) {
            return 0; // every wav was unreadable — already reported per file
        }
        var next = new TreeMap<String, String>();
        headersByName.forEach((name, headers) -> next.put(name, basename(headers.auxi().nextfilename())));
        var referenced = new HashSet<>(next.values());
        var heads = next.keySet().stream().filter(name -> !referenced.contains(name)).sorted().toList();

        if (heads.isEmpty()) {
            issue(dir, "", "no chain head — the next-filename references form a cycle");
            return 1;
        }

        var chainOf = new HashMap<String, String>(); // file -> head of its chain
        var chainTail = new HashMap<String, String>(); // head -> last file of its chain
        for (var head : heads) {
            var files = 0;
            var broken = false;
            var current = head;
            while (current != null && chainOf.putIfAbsent(current, head) == null) {
                files++;
                chainTail.put(head, current);
                var reference = next.get(current);
                if (reference.isBlank()) {
                    break; // clean chain end
                }
                if (!next.containsKey(reference)) {
                    issue(dir, current, "dangling reference -> %s (file missing)".formatted(reference));
                    broken = true;
                    break;
                }
                current = reference;
            }
            if (!broken) {
                System.out.println(Chalk.on("OK      ").green().toString() + new File(dir, head)
                        + " (" + files + " files, chain complete)");
            }
        }

        var unreachable = next.keySet().stream().filter(name -> !chainOf.containsKey(name)).sorted().toList();
        if (!unreachable.isEmpty()) {
            issue(dir, "", "files not reachable from any chain head: " + unreachable);
        }

        // Files sharing a series prefix AND frequency belong to one recording series. If such a
        // series consists of several chains, the auxi times decide what that means: a next chain
        // starting (almost) exactly where the previous one stopped is one recording whose chain
        // broke (issue); a real time gap means separate recordings (informational only).
        var seriesByKey = new TreeMap<String, List<String>>();
        next.keySet().forEach(name ->
                seriesByKey.computeIfAbsent(seriesKey(name), k -> new ArrayList<>()).add(name));
        seriesByKey.forEach((key, names) -> {
            var chains = names.stream().map(chainOf::get).filter(Objects::nonNull).distinct()
                    .sorted(Comparator.comparing((String head) -> headersByName.get(head).auxi().startTime(),
                            Comparator.nullsLast(Comparator.naturalOrder())))
                    .toList();
            if (chains.size() < 2) {
                return;
            }
            var gaps = 0;
            for (int i = 1; i < chains.size(); i++) {
                var tail = chainTail.get(chains.get(i - 1));
                var head = chains.get(i);
                var stop = headersByName.get(tail).auxi().stopTime();
                var start = headersByName.get(head).auxi().startTime();
                if (stop == null || start == null) {
                    issue(dir, key, "series splits into %d chains, continuity between %s and %s not decidable (invalid auxi times)"
                            .formatted(chains.size(), tail, head));
                } else if (Duration.between(stop, start).abs().compareTo(SEAMLESS_GAP) <= 0) {
                    issue(dir, key, "chain break: %s stops at %s and %s continues seamlessly at %s — one recording split into two chains"
                            .formatted(tail, stop.toInstant(), head, start.toInstant()));
                } else {
                    gaps++;
                }
            }
            if (gaps > 0) {
                System.out.println(Chalk.on("INFO    ").yellow().toString() + new File(dir, key)
                        + "  %d chains with time gaps between them — separate recordings, heads: %s"
                        .formatted(chains.size(), chains));
            }
        });
        return heads.size();
    }

    /**
     * Series key: filename prefix plus the frequency suffix — chained parts always stay on one
     * frequency, so files differing in frequency are never the same series even when the generic
     * recorder prefix (SDRuno, RSP_HDSDR, ...) matches.
     */
    private static String seriesKey(String name) {
        var matcher = FREQUENCY.matcher(name);
        var frequency = "";
        while (matcher.find()) {
            frequency = matcher.group(1);
        }
        var prefix = WavFilename.parse(name).prefix();
        return frequency.isEmpty() ? prefix : prefix + " " + frequency;
    }

    private void issue(File dir, String subject, String message) {
        issues++;
        System.out.println(Chalk.on("ISSUE   ").red().bold().toString() + new File(dir, subject) + "  " + message);
    }

    /** Strips a path prefix from a next-filename reference (some recorders store full paths). */
    private static String basename(String reference) {
        if (reference == null) {
            return "";
        }
        var trimmed = reference.trim();
        int slash = Math.max(trimmed.lastIndexOf('/'), trimmed.lastIndexOf('\\'));
        return slash < 0 ? trimmed : trimmed.substring(slash + 1);
    }

    private List<File> directories() throws IOException {
        if (!recursive) {
            return List.of(directory);
        }
        try (var stream = Files.walk(directory.toPath())) {
            return stream.filter(Files::isDirectory).map(Path::toFile).sorted().toList();
        }
    }
}
