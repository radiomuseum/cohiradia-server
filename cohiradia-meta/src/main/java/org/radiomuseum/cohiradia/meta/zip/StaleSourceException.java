package org.radiomuseum.cohiradia.meta.zip;

import java.io.IOException;

/**
 * A source file no longer matches the indexed size/mtime the virtual-zip layout was built from.
 * Continuing would mix bytes of different data generations into one archive, so streaming must be
 * aborted (spec §7.7).
 */
public class StaleSourceException extends IOException {

    public StaleSourceException(String message) {
        super(message);
    }
}
