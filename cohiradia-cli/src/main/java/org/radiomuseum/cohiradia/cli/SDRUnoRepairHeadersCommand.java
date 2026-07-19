package org.radiomuseum.cohiradia.cli;

import com.github.tomaslanger.chalk.Chalk;
import org.radiomuseum.cohiradia.meta.sdruno.SdrUnoHeaders;

import org.radiomuseum.cohiradia.meta.utils.ByteUtils;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Parameters;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributeView;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Callable;

/**
 * Checks the RIFF and data chunk sizes of SDRUno wav headers against the actual file size and
 * repairs them. Historic files written before the createHeader fix carry a RIFF size that is
 * 8 bytes too small (the data chunk header was missing from the sum).
 *
 * <p>Repairs are surgical: only the two 4-byte size fields are written in place. The header is
 * deliberately NOT re-serialized as a whole ({@code HeaderUtils.replaceHeader}) — a full rewrite
 * would silently normalize fields the parser does not round-trip byte-exactly (recomputed
 * day-of-week, trimmed/charset-decoded nextfilename), touching more than this tool promises.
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
                    patchSizeFields(file, expectedRiffSize, expectedDataSize);
                }
            } catch (RuntimeException | IOException e) {
                errors++;
                System.out.println(Chalk.on("ERROR   ").red().bold().toString() + file + "  " + e.getMessage());
            }
        }

        System.out.println();
        System.out.printf("%d ok, %d %s, %d errors%n", ok, repair, dryRun ? "would repair" : "repaired", errors);
        if (!dryRun && repair > 0) {
            // Timestamps are preserved on purpose — which also means the incremental checksum
            // indexer will NOT notice the changed bytes on its own.
            System.out.println(Chalk.on("Hinweis: Datei-Zeitstempel wurden bewahrt. Waren reparierte Dateien "
                    + "bereits checksummen-indexiert, sind deren crc32/sha256 jetzt veraltet und der "
                    + "inkrementelle Indexer erkennt das nicht — betroffene Recordings neu indexieren "
                    + "(crc32-Felder im descriptor.yaml entfernen und index-checksums laufen lassen).").yellow().toString());
        }
        return errors > 0 ? 1 : 0;
    }

    /** Offset of the 4-byte RIFF chunk size (directly after "RIFF"). */
    private static final int RIFF_SIZE_OFFSET = 4;
    /** Offset of the 4-byte data chunk size (data chunk header at 208, after its "data" tag). */
    private static final int DATA_SIZE_OFFSET = SdrUnoHeaders.HEADER_SIZE - 8 + 4;

    /**
     * Writes exactly the two little-endian DWORD size fields in place; no other byte is touched.
     * File timestamps are preserved: modified/access time are restored afterwards, the creation
     * stamp is never affected by an in-place write anyway. (Only the kernel-managed inode change
     * time cannot be kept — no userland process can set it.)
     */
    private static void patchSizeFields(File file, long riffSize, long dataSize) throws IOException {
        var path = file.toPath();
        var before = Files.readAttributes(path, BasicFileAttributes.class);
        try (var raf = new RandomAccessFile(file, "rw")) {
            raf.seek(RIFF_SIZE_OFFSET);
            raf.write(ByteUtils.longToBytes(riffSize));
            raf.seek(DATA_SIZE_OFFSET);
            raf.write(ByteUtils.longToBytes(dataSize));
        }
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
