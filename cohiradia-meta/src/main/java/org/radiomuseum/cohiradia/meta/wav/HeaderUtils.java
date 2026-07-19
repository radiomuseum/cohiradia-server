package org.radiomuseum.cohiradia.meta.wav;

import org.radiomuseum.cohiradia.meta.sdruno.FmtHeader;
import org.radiomuseum.cohiradia.meta.sdruno.RiffHeader;
import org.radiomuseum.cohiradia.meta.sdruno.SdrUnoHeaders;
import org.radiomuseum.cohiradia.meta.utils.ByteArrayBuilder;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.time.ZonedDateTime;

public class HeaderUtils {

    /** Absolute offset of the 96-byte auxi {@code nextfilename} field (auxi starts after RIFF+fmt). */
    public static final int NEXT_FILENAME_OFFSET = RiffHeader.length() + FmtHeader.length() + 76;
    public static final int NEXT_FILENAME_LENGTH = 96;

    /**
     * Re-serializes and rewrites the whole 216-byte header. Note that fields the parser does not
     * round-trip byte-exactly get normalized (recomputed day-of-week, trimmed nextfilename) — use
     * a surgical patch like {@link #clearNextFilename} when only one field must change.
     */
    public static void replaceHeader(SdrUnoHeaders headers, File fileToUpdate) throws IOException {
        var headerAsBytes = headers.toByteArray();
        try (RandomAccessFile raf = new RandomAccessFile(fileToUpdate, "rw")) {
            raf.seek(0);
            raf.write(headerAsBytes);
        }
    }

    /**
     * Zeroes exactly the auxi {@code nextfilename} field in place — used to drop a dangling
     * reference in the last file of a recording series without touching any other header byte.
     */
    public static void clearNextFilename(File fileToUpdate) throws IOException {
        try (RandomAccessFile raf = new RandomAccessFile(fileToUpdate, "rw")) {
            raf.seek(NEXT_FILENAME_OFFSET);
            raf.write(new byte[NEXT_FILENAME_LENGTH]);
        }
    }

    /** Absolute offset of the two 16-byte auxi SYSTEMTIME fields (start + stop). */
    public static final int AUXI_TIMES_OFFSET = RiffHeader.length() + FmtHeader.length() + 8;
    public static final int AUXI_TIMES_LENGTH = 32;

    /**
     * Writes exactly the auxi start/stop SYSTEMTIME fields in place (UTC-normalized) — used to
     * repair corrupt recording times without touching any other header byte.
     */
    public static void patchAuxiTimes(File fileToUpdate, ZonedDateTime start, ZonedDateTime stop) throws IOException {
        var bytes = ByteArrayBuilder.create(AUXI_TIMES_LENGTH)
                .append(start)
                .append(stop)
                .toByteArray();
        try (RandomAccessFile raf = new RandomAccessFile(fileToUpdate, "rw")) {
            raf.seek(AUXI_TIMES_OFFSET);
            raf.write(bytes);
        }
    }
}
