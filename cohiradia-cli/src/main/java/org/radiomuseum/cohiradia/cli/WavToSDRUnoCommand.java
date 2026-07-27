package org.radiomuseum.cohiradia.cli;

import com.github.tomaslanger.chalk.Chalk;
import org.radiomuseum.cohiradia.meta.sdruno.ForeignWavHeaders;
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
 * Converts one foreign IQ wav file — RF64 (e.g. an SDRconnect recording > 4 GB) or plain RIFF with
 * a non-SDRuno chunk set (e.g. SDR Console with its 'rcvr' chunk) — into chained SDRUno parts of
 * at most {@code --max-size-mb} (default 2 GiB), each with a full 216-byte SDRuno header. Foreign
 * files usually carry no SDRuno auxi chunk, so start time and center frequency are interpreted
 * from the source filename (timestamp {@code yyyyMMdd_HHmmss}, assumed UTC; frequency
 * {@code <n>Hz} or {@code <n>kHz}); an auxi chunk in the source and the explicit
 * {@code --start}/{@code --center-freq-hz} options take precedence over the filename. Part names
 * follow the transformer convention ({@code <prefix>_SDRuno_<utc-timestamp>Z_<kHz>kHz_partN.wav}).
 * The source file is left untouched — remove or move it afterwards.
 */
@Command(name = "wav-to-sdruno", aliases = "rf64-to-sdruno", mixinStandardHelpOptions = true, version = "1.0",
        description = "Convert a foreign IQ wav (RF64/SDRconnect, SDR Console, ...) into chained SDRUno parts.")
class WavToSDRUnoCommand implements Callable<Integer> {

    private static final DateTimeFormatter NAME_TIMESTAMP =
            DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss").withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter TIMESTAMP = DateTimeFormatter.ofPattern("yyyyMMdd HHmmss");

    /** SDRconnect: ..._20240610_073256_... — the trailing Z of SDRuno-style names is optional. */
    private static final Pattern FILENAME_TIMESTAMP = Pattern.compile("(\\d{8})_(\\d{6})Z?");
    private static final Pattern FILENAME_FREQUENCY = Pattern.compile("(\\d+)(k?)Hz", Pattern.CASE_INSENSITIVE);

    private static final short FORMAT_PCM = 1;
    private static final short FORMAT_EXTENSIBLE = (short) 0xFFFE;

    @Parameters(index = "0", description = "The foreign wav file to convert.")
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
        System.out.println(Chalk.on("WAV → SDRUno" + (dryRun ? " (dry run)" : "")).blue().bold().toString());

        if (source == null || !source.isFile() || !source.getName().endsWith(".wav")) {
            System.out.println(Chalk.on("Source wav file does not exist. Abort.").red().bold().toString());
            return 1;
        }
        if (maxSizeMb < 1) {
            System.out.println(Chalk.on("--max-size-mb must be positive. Abort.").red().bold().toString());
            return 1;
        }
        if (isSdrUno(source)) {
            System.out.println(Chalk.on("Already a valid SDRUno file — use 'sdruno-split' to split it. Abort.")
                    .red().bold().toString());
            return 1;
        }

        ForeignWavHeaders wav;
        try {
            wav = ForeignWavHeaders.create(source);
        } catch (RuntimeException e) {
            System.out.println(Chalk.on(e.getMessage()).red().bold().toString());
            return 1;
        }
        var fmt = wav.fmt();
        // The SDRuno header written here hard-codes the archive sample layout (16-bit stereo I/Q,
        // block align 4) — any other source layout would yield a header lying about the payload.
        if (fmt.nChannels() != 2 || fmt.nBitsPerSample() != 16 || fmt.nBlockAlign() != 4
                || (fmt.formatTag() != FORMAT_PCM && fmt.formatTag() != FORMAT_EXTENSIBLE)) {
            System.out.println(Chalk.on(("Unsupported sample layout (formatTag=%d, channels=%d, bits=%d, blockAlign=%d) "
                    + "— SDRuno headers require 16-bit stereo I/Q. Abort.")
                    .formatted(fmt.formatTag(), fmt.nChannels(), fmt.nBitsPerSample(), fmt.nBlockAlign()))
                    .red().bold().toString());
            return 1;
        }
        if (fmt.formatTag() == FORMAT_EXTENSIBLE) {
            System.out.println(Chalk.on("WAVE_FORMAT_EXTENSIBLE fmt chunk — assuming plain 16-bit PCM payload.")
                    .yellow().toString());
        }
        int sampleRate = fmt.nSamplesPerSec();
        if (sampleRate <= 0) {
            System.out.println(Chalk.on("Invalid sample rate: " + sampleRate + ". Abort.").red().bold().toString());
            return 1;
        }

        var start = resolveStart(wav);
        if (start == null) {
            System.out.println(Chalk.on("No start time: neither --start, nor an auxi chunk, nor a "
                    + "yyyyMMdd_HHmmss timestamp in the filename. Abort.").red().bold().toString());
            return 1;
        }
        Long centerFreqHz = resolveCenterFreq(wav);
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

        long payload = resolvePayload(wav);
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

        System.out.println("Format:    " + wav.format());
        System.out.println("Start:     %s  [%s]".formatted(start, startSource(wav)));
        System.out.println("Frequenz:  %d Hz  [%s]".formatted(centerFreqHz, frequencySource(wav)));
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
                        wav.dataOffset() + (long) i * partPayload, size);
            }
        }

        int verified = verifyParts(directory, names, sizes);

        System.out.println();
        System.out.printf("%d parts written, %d verified ok%n", parts, verified);
        System.out.println(Chalk.on("Hinweis: Quelldatei [" + source.getName() + "] anschliessend entfernen oder "
                + "verschieben. Danach: sdruno-verify-series zur Kontrolle laufen lassen.").yellow().toString());
        return verified == parts ? 0 : 1;
    }

    private static boolean isSdrUno(File file) {
        try {
            SdrUnoHeaders.create(file);
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /**
     * Payload according to the header, bounded by what the file actually holds. Foreign recorders
     * may leave the 32-bit data size as 0 or the sentinel (or the recording was cut off) — then
     * everything behind the data chunk header counts.
     */
    private long resolvePayload(ForeignWavHeaders wav) {
        long available = source.length() - wav.dataOffset();
        if (wav.dataSize() == 0 || wav.dataSize() == ForeignWavHeaders.SIZE_SENTINEL) {
            System.out.println(Chalk.on("Header carries no usable data size (%d) — using the %d bytes after the data chunk header."
                    .formatted(wav.dataSize(), available)).yellow().toString());
            return available;
        }
        if (wav.dataSize() != available) {
            System.out.println(Chalk.on(("Header data size (%d) and bytes after the data chunk header (%d) differ "
                    + "— using the smaller value.").formatted(wav.dataSize(), available)).yellow().toString());
        }
        return Math.min(wav.dataSize(), available);
    }

    /** Precedence: --start, then a parseable auxi start time, then the filename timestamp (UTC). */
    private ZonedDateTime resolveStart(ForeignWavHeaders wav) {
        if (startOverride != null) {
            return parseStartOverride(startOverride);
        }
        if (wav.auxi() != null && wav.auxi().startTime() != null) {
            return wav.auxi().startTime();
        }
        return parseFilenameTimestamp(source.getName());
    }

    private String startSource(ForeignWavHeaders wav) {
        if (startOverride != null) {
            return "--start";
        }
        return wav.auxi() != null && wav.auxi().startTime() != null ? "auxi chunk" : "filename";
    }

    /** Precedence: --center-freq-hz, then a non-zero auxi frequency, then the filename token. */
    private Long resolveCenterFreq(ForeignWavHeaders wav) {
        if (centerFreqOverride != null) {
            return centerFreqOverride;
        }
        if (wav.auxi() != null && wav.auxi().centerFreq() > 0) {
            return (long) wav.auxi().centerFreq();
        }
        return parseFilenameFrequency(source.getName());
    }

    private String frequencySource(ForeignWavHeaders wav) {
        if (centerFreqOverride != null) {
            return "--center-freq-hz";
        }
        return wav.auxi() != null && wav.auxi().centerFreq() > 0 ? "auxi chunk" : "filename";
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
