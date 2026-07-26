package org.radiomuseum.cohiradia.cli;

import com.github.tomaslanger.chalk.Chalk;
import org.radiomuseum.cohiradia.meta.sdruno.Rf64Headers;
import org.radiomuseum.cohiradia.meta.sdruno.SdrUnoHeaders;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Parameters;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.StandardOpenOption;
import java.time.DateTimeException;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.regex.Pattern;

/**
 * Converts one RF64 wav file (e.g. an SDRconnect recording > 4 GB) into chained SDRUno parts of at
 * most {@code --max-size-mb} (default 2 GiB), each with a full 216-byte SDRuno header. RF64 files
 * usually carry no auxi chunk, so start time and center frequency are interpreted from the source
 * filename (timestamp {@code yyyyMMdd_HHmmss}, assumed UTC; frequency {@code <n>Hz} or
 * {@code <n>kHz}); an auxi chunk in the source and the explicit {@code --start}/{@code
 * --center-freq-hz} options take precedence over the filename. Part names follow the transformer
 * convention ({@code <prefix>_SDRuno_<utc-timestamp>Z_<kHz>kHz_partN.wav}). The source file is
 * left untouched — remove or move it afterwards.
 */
@Command(name = "rf64-to-sdruno", mixinStandardHelpOptions = true, version = "1.0",
        description = "Convert an RF64 wav file (e.g. SDRconnect) into chained SDRUno parts.")
class RF64ToSDRUnoCommand implements Callable<Integer> {

    private static final DateTimeFormatter NAME_TIMESTAMP =
            DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss").withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter TIMESTAMP = DateTimeFormatter.ofPattern("yyyyMMdd HHmmss");

    /** SDRconnect: ..._20240610_073256_... — the trailing Z of SDRuno-style names is optional. */
    private static final Pattern FILENAME_TIMESTAMP = Pattern.compile("(\\d{8})_(\\d{6})Z?");
    private static final Pattern FILENAME_FREQUENCY = Pattern.compile("(\\d+)(k?)Hz", Pattern.CASE_INSENSITIVE);

    @Parameters(index = "0", description = "The RF64 wav file to convert.")
    private File source;

    @CommandLine.Option(
            names = "--max-size-mb",
            defaultValue = "2048",
            description = "Maximale Grösse einer Teildatei in MiB (Default: 2048 = 2 GiB)."
    )
    private int maxSizeMb;

    @CommandLine.Option(
            names = "--start",
            description = "Startzeit UTC (yyyyMMdd_HHmmss oder ISO-8601, z.B. 2024-06-10T07:32:56Z); "
                    + "übersteuert auxi-Chunk und Filename."
    )
    private String startOverride;

    @CommandLine.Option(
            names = "--center-freq-hz",
            description = "Center-Frequenz in Hz; übersteuert auxi-Chunk und Filename."
    )
    private Long centerFreqOverride;

    @CommandLine.Option(
            names = "--prefix",
            description = "Serien-Prefix der Zieldateien (Default: Filename-Teil vor dem Timestamp)."
    )
    private String prefix;

    @CommandLine.Option(
            names = "--dry-run",
            description = "Nur den Plan anzeigen, nichts schreiben."
    )
    private boolean dryRun;

    @Override
    public Integer call() throws IOException {
        System.out.println();
        System.out.println(Chalk.on("RF64 → SDRUno" + (dryRun ? " (dry run)" : "")).blue().bold().toString());

        if (source == null || !source.isFile() || !source.getName().endsWith(".wav")) {
            System.out.println(Chalk.on("Source wav file does not exist. Abort.").red().bold().toString());
            return 1;
        }
        if (maxSizeMb < 1) {
            System.out.println(Chalk.on("--max-size-mb must be positive. Abort.").red().bold().toString());
            return 1;
        }
        if (!Rf64Headers.isRf64(source)) {
            System.out.println(Chalk.on("Not an RF64 file — for plain SDRUno wavs use 'sdruno-split'. Abort.")
                    .red().bold().toString());
            return 1;
        }

        var rf64 = Rf64Headers.create(source);
        var fmt = rf64.fmt();
        // The SDRuno header written here hard-codes the archive sample layout (16-bit stereo I/Q,
        // block align 4) — any other source layout would yield a header lying about the payload.
        if (fmt.formatTag() != 1 || fmt.nChannels() != 2 || fmt.nBitsPerSample() != 16 || fmt.nBlockAlign() != 4) {
            System.out.println(Chalk.on(("Unsupported sample layout (formatTag=%d, channels=%d, bits=%d, blockAlign=%d) "
                    + "— SDRuno headers require 16-bit stereo I/Q. Abort.")
                    .formatted(fmt.formatTag(), fmt.nChannels(), fmt.nBitsPerSample(), fmt.nBlockAlign()))
                    .red().bold().toString());
            return 1;
        }
        int sampleRate = fmt.nSamplesPerSec();
        if (sampleRate <= 0) {
            System.out.println(Chalk.on("Invalid sample rate: " + sampleRate + ". Abort.").red().bold().toString());
            return 1;
        }

        var start = resolveStart(rf64);
        if (start == null) {
            System.out.println(Chalk.on("No start time: neither --start, nor an auxi chunk, nor a "
                    + "yyyyMMdd_HHmmss timestamp in the filename. Abort.").red().bold().toString());
            return 1;
        }
        Long centerFreqHz = resolveCenterFreq(rf64);
        if (centerFreqHz == null) {
            System.out.println(Chalk.on("No center frequency: neither --center-freq-hz, nor an auxi chunk, nor a "
                    + "<n>Hz/<n>kHz token in the filename. Abort.").red().bold().toString());
            return 1;
        }
        if (centerFreqHz <= 0 || centerFreqHz > Integer.MAX_VALUE) {
            System.out.println(Chalk.on("Center frequency out of range: " + centerFreqHz + " Hz. Abort.")
                    .red().bold().toString());
            return 1;
        }

        long available = source.length() - rf64.dataOffset();
        long payload = Math.min(rf64.dataSize(), available);
        if (rf64.dataSize() != available) {
            System.out.println(Chalk.on(("ds64 data size (%d) and bytes after the data chunk header (%d) differ "
                    + "— using the smaller value.").formatted(rf64.dataSize(), available)).yellow().toString());
        }
        if (payload <= 0) {
            System.out.println(Chalk.on("No payload behind the data chunk header. Abort.").red().bold().toString());
            return 1;
        }

        // MiB and the 216-byte header are both multiples of the block align (4), so parts never
        // split a sample frame.
        long partPayload = maxSizeMb * 1024L * 1024L - SdrUnoHeaders.HEADER_SIZE;
        int parts = (int) ((payload + partPayload - 1) / partPayload);
        var seriesPrefix = prefix != null ? prefix : defaultPrefix(source.getName());
        long kHz = centerFreqHz / 1000;

        System.out.println("Start:     %s  [%s]".formatted(start, startSource(rf64)));
        System.out.println("Frequenz:  %d Hz  [%s]".formatted(centerFreqHz, frequencySource(rf64)));
        System.out.println("Payload:   %d bytes, %d part(s)".formatted(payload, parts));

        // Plan all parts up front: names, payload sizes, proportional times.
        var names = new ArrayList<String>();
        var sizes = new ArrayList<Long>();
        var starts = new ArrayList<ZonedDateTime>();
        for (int part = 1; part <= parts; part++) {
            long offset = (part - 1) * partPayload;
            long size = Math.min(payload - offset, partPayload);
            var startOfPart = start.plus(offset / 4 * 1000L / sampleRate, ChronoUnit.MILLIS);
            var partSuffix = parts > 1 ? "_part" + part : "";
            names.add("%s_SDRuno_%sZ_%dkHz%s.wav".formatted(seriesPrefix, NAME_TIMESTAMP.format(startOfPart), kHz, partSuffix));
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
        if (dryRun) {
            return 0;
        }

        try (var in = FileChannel.open(source.toPath(), StandardOpenOption.READ)) {
            for (int i = 0; i < parts; i++) {
                var next = i + 1 < parts ? names.get(i + 1) : "";
                long size = sizes.get(i);
                var endOfPart = starts.get(i).plus(size / 4 * 1000L / sampleRate, ChronoUnit.MILLIS);
                byte[] header = SdrUnoHeaders.createHeader(size, (int) (long) centerFreqHz, sampleRate,
                        next, starts.get(i), endOfPart);
                writePart(in, new File(directory, names.get(i)), header,
                        rf64.dataOffset() + (long) i * partPayload, size);
            }
        }

        int verified = verifyParts(directory, names, sizes);

        System.out.println();
        System.out.printf("%d parts written, %d verified ok%n", parts, verified);
        System.out.println(Chalk.on("Hinweis: RF64-Quelldatei [" + source.getName() + "] anschliessend entfernen oder "
                + "verschieben. Danach: sdruno-verify-series zur Kontrolle laufen lassen.").yellow().toString());
        return verified == parts ? 0 : 1;
    }

    /** Precedence: --start, then a parseable auxi start time, then the filename timestamp (UTC). */
    private ZonedDateTime resolveStart(Rf64Headers rf64) {
        if (startOverride != null) {
            return parseStartOverride(startOverride);
        }
        if (rf64.auxi() != null && rf64.auxi().startTime() != null) {
            return rf64.auxi().startTime();
        }
        return parseFilenameTimestamp(source.getName());
    }

    private String startSource(Rf64Headers rf64) {
        if (startOverride != null) {
            return "--start";
        }
        return rf64.auxi() != null && rf64.auxi().startTime() != null ? "auxi chunk" : "filename";
    }

    /** Precedence: --center-freq-hz, then a non-zero auxi frequency, then the filename token. */
    private Long resolveCenterFreq(Rf64Headers rf64) {
        if (centerFreqOverride != null) {
            return centerFreqOverride;
        }
        if (rf64.auxi() != null && rf64.auxi().centerFreq() > 0) {
            return (long) rf64.auxi().centerFreq();
        }
        return parseFilenameFrequency(source.getName());
    }

    private String frequencySource(Rf64Headers rf64) {
        if (centerFreqOverride != null) {
            return "--center-freq-hz";
        }
        return rf64.auxi() != null && rf64.auxi().centerFreq() > 0 ? "auxi chunk" : "filename";
    }

    private static ZonedDateTime parseStartOverride(String value) {
        try {
            var matcher = FILENAME_TIMESTAMP.matcher(value);
            if (matcher.matches()) {
                return LocalDateTime.parse(matcher.group(1) + " " + matcher.group(2), TIMESTAMP).atZone(ZoneOffset.UTC);
            }
            return ZonedDateTime.parse(value).withZoneSameInstant(ZoneOffset.UTC);
        } catch (DateTimeException e) {
            return null;
        }
    }

    static ZonedDateTime parseFilenameTimestamp(String name) {
        var matcher = FILENAME_TIMESTAMP.matcher(name);
        while (matcher.find()) {
            try {
                return LocalDateTime.parse(matcher.group(1) + " " + matcher.group(2), TIMESTAMP).atZone(ZoneOffset.UTC);
            } catch (DateTimeException e) {
                // eight digits that are no date (e.g. a serial number) — keep scanning
            }
        }
        return null;
    }

    static Long parseFilenameFrequency(String name) {
        var matcher = FILENAME_FREQUENCY.matcher(name);
        if (!matcher.find()) {
            return null;
        }
        long value = Long.parseLong(matcher.group(1));
        return matcher.group(2).isEmpty() ? value : value * 1000;
    }

    /** Everything before the filename timestamp (trailing separator stripped), or the bare basename. */
    static String defaultPrefix(String filename) {
        var matcher = FILENAME_TIMESTAMP.matcher(filename);
        if (matcher.find() && matcher.start() > 0) {
            var head = filename.substring(0, matcher.start());
            return head.endsWith("_") || head.endsWith("-") ? head.substring(0, head.length() - 1) : head;
        }
        return filename.substring(0, filename.length() - ".wav".length());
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

    /** Re-reads every written part: parseable SDRuno header, exact size, intact chain reference. */
    private int verifyParts(File directory, List<String> names, List<Long> sizes) {
        int verified = 0;
        for (int i = 0; i < names.size(); i++) {
            var file = new File(directory, names.get(i));
            var parsed = SdrUnoHeaders.create(file);
            long expectedLength = sizes.get(i) + SdrUnoHeaders.HEADER_SIZE;
            var expectedNext = i + 1 < names.size() ? names.get(i + 1) : "";
            boolean ok = file.length() == expectedLength
                    && parsed.riff().filesize() == expectedLength - 8
                    && parsed.data().fileSize() == sizes.get(i)
                    && parsed.auxi().startTime() != null
                    && Objects.equals(parsed.auxi().nextfilename(), expectedNext);
            if (ok) {
                verified++;
                System.out.println(Chalk.on("VERIFY  ").green().toString() + names.get(i));
            } else {
                System.out.println(Chalk.on("BROKEN  ").red().bold().toString() + names.get(i));
            }
        }
        return verified;
    }
}