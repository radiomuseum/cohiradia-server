package org.radiomuseum.cohiradia.cli;

import com.github.tomaslanger.chalk.Chalk;
import org.radiomuseum.cohiradia.meta.sdruno.SdrUnoHeaders;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Parameters;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.StandardOpenOption;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Callable;

/**
 * Splits one large SDRUno wav file into parts of at most {@code --max-size-mb} (default 2 GiB),
 * each with a correct 216-byte header: RIFF/data sizes, proportional auxi start/stop times derived
 * from the source start time and sample rate, and a proper next-filename chain. Part names follow
 * the transformer convention ({@code <prefix>_SDRuno_<utc-timestamp>_<kHz>kHz_partN.wav}). If the
 * source itself references a next file, the last part inherits that reference so an outer chain
 * stays intact. The source file is left untouched — remove or move it afterwards, otherwise it
 * shows up as a second chain head.
 */
@Command(name = "sdruno-split", mixinStandardHelpOptions = true, version = "1.0",
        description = "Split a large SDRUno wav file into chained parts.")
class SDRUnoSplitCommand implements Callable<Integer> {

    private static final DateTimeFormatter NAME_TIMESTAMP =
            DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss").withZone(ZoneOffset.UTC);

    @Parameters(index = "0", description = "The SDRUno wav file to split.")
    private File source;

    @CommandLine.Option(
            names = "--max-size-mb",
            defaultValue = "2048",
            description = "Maximale Grösse einer Teildatei in MiB (Default: 2048 = 2 GiB)."
    )
    private int maxSizeMb;

    @CommandLine.Option(
            names = "--dry-run",
            description = "Nur den Plan anzeigen, nichts schreiben."
    )
    private boolean dryRun;

    @Override
    public Integer call() throws IOException {
        System.out.println();
        System.out.println(Chalk.on("SDRUno Split" + (dryRun ? " (dry run)" : "")).blue().bold().toString());

        if (source == null || !source.isFile() || !source.getName().endsWith(".wav")) {
            System.out.println(Chalk.on("Source wav file does not exist. Abort.").red().bold().toString());
            return 1;
        }
        if (maxSizeMb < 1) {
            System.out.println(Chalk.on("--max-size-mb must be positive. Abort.").red().bold().toString());
            return 1;
        }

        var headers = SdrUnoHeaders.create(source);
        var start = headers.auxi().startTime();
        int sampleRate = headers.fmt().nSamplesPerSec();
        if (start == null) {
            System.out.println(Chalk.on("Invalid auxi times — run 'sdruno-repair-times' first. Abort.").red().bold().toString());
            return 1;
        }
        if (sampleRate <= 0) {
            System.out.println(Chalk.on("Invalid sample rate: " + sampleRate + ". Abort.").red().bold().toString());
            return 1;
        }

        long partPayload = maxSizeMb * 1024L * 1024L - SdrUnoHeaders.HEADER_SIZE;
        long payload = source.length() - SdrUnoHeaders.HEADER_SIZE;
        int parts = (int) ((payload + partPayload - 1) / partPayload);
        if (parts <= 1) {
            System.out.println(Chalk.on("File already fits into one part (%d bytes). Nothing to do."
                    .formatted(source.length())).green().toString());
            return 0;
        }

        var prefix = seriesPrefix(source.getName());
        int kHz = headers.auxi().centerFreq() / 1000;
        var sourceNext = basename(headers.auxi().nextfilename());

        // Plan all parts up front: names, payload sizes, proportional times.
        var names = new ArrayList<String>();
        var sizes = new ArrayList<Long>();
        var starts = new ArrayList<ZonedDateTime>();
        for (int part = 1; part <= parts; part++) {
            long offset = (part - 1) * partPayload;
            long size = Math.min(payload - offset, partPayload);
            var startOfPart = start.plus(offset / 4 * 1000L / sampleRate, ChronoUnit.MILLIS);
            names.add("%s_SDRuno_%sZ_%dkHz_part%d.wav".formatted(prefix, NAME_TIMESTAMP.format(startOfPart), kHz, part));
            sizes.add(size);
            starts.add(startOfPart);
        }

        var directory = source.getParentFile();
        for (var name : names) {
            if (new File(directory, name).exists()) {
                System.out.println(Chalk.on("Target exists, aborting before writing anything: " + name).red().bold().toString());
                return 1;
            }
        }

        for (int i = 0; i < parts; i++) {
            System.out.println(Chalk.on(dryRun ? "PLAN    " : "WRITE   ").yellow().bold().toString()
                    + names.get(i) + "  [%d bytes payload, start %s]".formatted(sizes.get(i), starts.get(i)));
        }
        if (!sourceNext.isBlank()) {
            System.out.println(Chalk.on("Letzter Teil erbt die bestehende Referenz der Quelle: " + sourceNext).yellow().toString());
        }
        if (dryRun) {
            return 0;
        }

        try (var in = FileChannel.open(source.toPath(), StandardOpenOption.READ)) {
            for (int i = 0; i < parts; i++) {
                var next = i + 1 < parts ? names.get(i + 1) : sourceNext;
                long size = sizes.get(i);
                var endOfPart = starts.get(i).plus(size / 4 * 1000L / sampleRate, ChronoUnit.MILLIS);
                byte[] header = SdrUnoHeaders.createHeader(size, headers.auxi().centerFreq(), sampleRate,
                        next, starts.get(i), endOfPart);
                writePart(in, new File(directory, names.get(i)), header,
                        SdrUnoHeaders.HEADER_SIZE + (long) i * partPayload, size);
            }
        }

        int verified = verifyParts(directory, names, sizes);
        warnAboutReferencesToSource(directory);

        System.out.println();
        System.out.printf("%d parts written, %d verified ok%n", parts, verified);
        System.out.println(Chalk.on("Hinweis: Quelldatei [" + source.getName() + "] anschliessend entfernen oder "
                + "verschieben — solange sie neben den Teilen liegt, meldet sdruno-verify-series zwei Kettenköpfe. "
                + "Danach: sdruno-verify-series zur Kontrolle laufen lassen.").yellow().toString());
        return verified == parts ? 0 : 1;
    }

    /** Header plus the payload slice, copied with transferTo (fast path, no userland buffering). */
    private static void writePart(FileChannel in, File target, byte[] header, long sourceOffset, long payload)
            throws IOException {
        try (var out = FileChannel.open(target.toPath(), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            out.write(ByteBuffer.wrap(header));
            long position = sourceOffset;
            long remaining = payload;
            while (remaining > 0) {
                long moved = in.transferTo(position, remaining, out);
                if (moved <= 0) {
                    throw new IOException("transferTo stalled at source position " + position);
                }
                position += moved;
                remaining -= moved;
            }
        }
    }

    /** Re-reads every written part: parseable header, exact size, intact chain reference. */
    private int verifyParts(File directory, List<String> names, List<Long> sizes) {
        int verified = 0;
        for (int i = 0; i < names.size(); i++) {
            var file = new File(directory, names.get(i));
            var parsed = SdrUnoHeaders.create(file);
            long expectedLength = sizes.get(i) + SdrUnoHeaders.HEADER_SIZE;
            var expectedNext = i + 1 < names.size() ? names.get(i + 1) : basename(parsed.auxi().nextfilename());
            boolean ok = file.length() == expectedLength
                    && parsed.riff().filesize() == expectedLength - 8
                    && parsed.data().fileSize() == sizes.get(i)
                    && parsed.auxi().startTime() != null
                    && Objects.equals(basename(parsed.auxi().nextfilename()), expectedNext);
            if (ok) {
                verified++;
                System.out.println(Chalk.on("VERIFY  ").green().toString() + names.get(i));
            } else {
                System.out.println(Chalk.on("BROKEN  ").red().bold().toString() + names.get(i));
            }
        }
        return verified;
    }

    /** Other wav files pointing at the source would dangle once it is removed — surface them. */
    private void warnAboutReferencesToSource(File directory) {
        for (var file : Objects.requireNonNull(directory.listFiles((d, n) -> n.endsWith(".wav")))) {
            if (file.equals(source)) {
                continue;
            }
            try {
                if (basename(SdrUnoHeaders.create(file).auxi().nextfilename()).equals(source.getName())) {
                    System.out.println(Chalk.on("ACHTUNG ").red().bold().toString() + file.getName()
                            + " referenziert die Quelldatei — Referenz auf den ersten Teil umbiegen "
                            + "(sdruno-verify-series deckt das auf).");
                }
            } catch (RuntimeException e) {
                // unreadable neighbor — not this tool's concern
            }
        }
    }

    /** Series prefix: everything before "_SDRuno_", or the bare basename for non-standard names. */
    private static String seriesPrefix(String filename) {
        int marker = filename.indexOf("_SDRuno_");
        return marker > 0 ? filename.substring(0, marker) : filename.substring(0, filename.length() - ".wav".length());
    }

    private static String basename(String reference) {
        if (reference == null) {
            return "";
        }
        var trimmed = reference.trim();
        int slash = Math.max(trimmed.lastIndexOf('/'), trimmed.lastIndexOf('\\'));
        return slash < 0 ? trimmed : trimmed.substring(slash + 1);
    }
}
