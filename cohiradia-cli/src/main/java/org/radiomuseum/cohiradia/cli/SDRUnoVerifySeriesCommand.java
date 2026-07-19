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
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.regex.Pattern;

/**
 * Read-only verification of wav recording series in a directory: every series (grouped by the
 * parsed filename prefix) must form exactly one complete next-filename chain — one head, no
 * dangling references, no cycles, every file reachable — and every filename timestamp
 * ({@code _yyyyMMdd_HHmmssZ_}) must match the auxi start time in the header (UTC, second
 * precision). Reports findings per file/series; exit code 1 when anything is off.
 */
@Command(name = "sdruno-verify-series", mixinStandardHelpOptions = true, version = "1.0",
        description = "Verify wav chains and filename timestamps in a directory.")
class SDRUnoVerifySeriesCommand implements Callable<Integer> {

    private static final Pattern FILENAME_TIMESTAMP = Pattern.compile("_(\\d{8})_(\\d{6})Z_");
    private static final DateTimeFormatter TIMESTAMP = DateTimeFormatter.ofPattern("yyyyMMdd HHmmss");

    @Parameters(index = "0", description = "The SDRUno directory.")
    private File directory;

    @CommandLine.Option(
            names = "--recursive",
            description = "Unterverzeichnisse einbeziehen (jedes Verzeichnis wird separat geprüft)."
    )
    private boolean recursive;

    private int issues = 0;

    @Override
    public Integer call() throws IOException {
        System.out.println();
        System.out.println(Chalk.on("SDRUno Verify Series").blue().bold().toString());

        if (directory == null || !directory.exists() || !directory.isDirectory()) {
            System.out.println(Chalk.on("SDRUno directory does not exist. Abort.").red().bold().toString());
            return 1;
        }

        int series = 0;
        for (var dir : directories()) {
            series += verifyDirectory(dir);
        }

        System.out.println();
        System.out.printf("%d series checked, %d issues%n", series, issues);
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

        headersByName.forEach((name, headers) -> verifyFilenameTimestamp(dir, name, headers));

        // Group by series prefix and verify each chain.
        var seriesByPrefix = new TreeMap<String, List<String>>();
        headersByName.keySet().forEach(name ->
                seriesByPrefix.computeIfAbsent(WavFilename.parse(name).prefix(), p -> new ArrayList<>()).add(name));
        seriesByPrefix.forEach((prefix, names) -> verifyChain(dir, prefix, names, headersByName));
        return seriesByPrefix.size();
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
     * One series must be one complete chain: exactly one head (a file no other file references),
     * every reference resolving to an existing file, no cycles, and every file reachable.
     */
    private void verifyChain(File dir, String prefix, List<String> names, Map<String, SdrUnoHeaders> headersByName) {
        int issuesBefore = issues;
        var next = new HashMap<String, String>();
        for (var name : names) {
            next.put(name, basename(headersByName.get(name).auxi().nextfilename()));
        }
        var referenced = new HashSet<>(next.values());
        var heads = names.stream().filter(name -> !referenced.contains(name)).sorted().toList();

        if (heads.isEmpty()) {
            issue(dir, prefix, "series has no chain head — the references form a cycle");
            return;
        }
        if (heads.size() > 1) {
            issue(dir, prefix, "series splits into %d fragments, heads: %s".formatted(heads.size(), heads));
        }

        var visited = new HashSet<String>();
        for (var head : heads) {
            var current = head;
            while (current != null && visited.add(current)) {
                var reference = next.get(current);
                if (reference.isBlank()) {
                    break; // clean chain end
                }
                if (!next.containsKey(reference)) {
                    issue(dir, prefix, "dangling reference %s -> %s (file missing)".formatted(current, reference));
                    break;
                }
                current = reference;
            }
        }
        var unreachable = names.stream().filter(name -> !visited.contains(name)).sorted().toList();
        if (!unreachable.isEmpty()) {
            issue(dir, prefix, "files not reachable from any chain head: " + unreachable);
        }
        if (issuesBefore == issues) {
            System.out.println(Chalk.on("OK      ").green().toString() + dir + "  " + prefix
                    + " (" + names.size() + " files, chain complete)");
        }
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
