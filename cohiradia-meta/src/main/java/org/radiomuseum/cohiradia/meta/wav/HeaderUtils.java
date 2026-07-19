package org.radiomuseum.cohiradia.meta.wav;

import org.radiomuseum.cohiradia.meta.sdruno.FmtHeader;
import org.radiomuseum.cohiradia.meta.sdruno.RiffHeader;
import org.radiomuseum.cohiradia.meta.sdruno.SdrUnoHeaders;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;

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
}
