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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Callable;

/**
 * Checks the RIFF and data chunk sizes of SDRUno wav headers against the actual file size and
 * repairs them. Historic files written before the createHeader fix carry a RIFF size that is
 * 8 bytes too small (the data chunk header was missing from the sum).
 */
@Command(name = "sdruno-repair-headers", mixinStandardHelpOptions = true, version = "1.0",
        description = "Check SDRUno wav header sizes against the file size and repair them.")
class SDRUnoRepairHeadersCommand implements Callable<Integer> {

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
        System.out.println(Chalk.on("SDRUno Repair Headers" + (dryRun ? " (dry run)" : "")).blue().bold().toString());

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
                long expectedRiffSize = file.length() - 8;
                long expectedDataSize = file.length() - SdrUnoHeaders.HEADER_SIZE;

                var issues = new ArrayList<String>();
                if (headers.riff().filesize() != expectedRiffSize) {
                    issues.add("riff.filesize %d -> %d".formatted(headers.riff().filesize(), expectedRiffSize));
                }
                if (headers.data().fileSize() != expectedDataSize) {
                    issues.add("data.filesize %d -> %d".formatted(headers.data().fileSize(), expectedDataSize));
                }

                if (issues.isEmpty()) {
                    ok++;
                    System.out.println(Chalk.on("OK      ").green().toString() + file);
                    continue;
                }

                repair++;
                var label = dryRun ? "REPAIR? " : "REPAIR  ";
                System.out.println(Chalk.on(label).yellow().bold().toString() + file + "  [" + String.join(", ", issues) + "]");
                if (!dryRun) {
                    headers.riff().filesize(expectedRiffSize);
                    headers.data().fileSize(expectedDataSize);
                    HeaderUtils.replaceHeader(headers, file);
                }
            } catch (RuntimeException | IOException e) {
                errors++;
                System.out.println(Chalk.on("ERROR   ").red().bold().toString() + file + "  " + e.getMessage());
            }
        }

        System.out.println();
        System.out.printf("%d ok, %d %s, %d errors%n", ok, repair, dryRun ? "would repair" : "repaired", errors);
        return errors > 0 ? 1 : 0;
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
