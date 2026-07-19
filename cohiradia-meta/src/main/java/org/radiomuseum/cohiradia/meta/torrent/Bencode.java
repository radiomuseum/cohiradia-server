package org.radiomuseum.cohiradia.meta.torrent;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;

/**
 * Minimal bencode writer (BEP 3) for building torrent files. Supported values: byte[] and String
 * (as byte strings), Number (as integer), List and SortedMap (dictionaries — bencode requires
 * keys in lexicographic byte order, which a TreeMap of ASCII keys guarantees).
 */
final class Bencode {

    private Bencode() {
    }

    static byte[] encode(Object value) {
        var out = new ByteArrayOutputStream();
        write(value, out);
        return out.toByteArray();
    }

    private static void write(Object value, ByteArrayOutputStream out) {
        try {
            if (value instanceof byte[] bytes) {
                out.write(Integer.toString(bytes.length).getBytes(StandardCharsets.US_ASCII));
                out.write(':');
                out.write(bytes);
            } else if (value instanceof String string) {
                write(string.getBytes(StandardCharsets.UTF_8), out);
            } else if (value instanceof Number number) {
                out.write('i');
                out.write(Long.toString(number.longValue()).getBytes(StandardCharsets.US_ASCII));
                out.write('e');
            } else if (value instanceof List<?> list) {
                out.write('l');
                for (var element : list) {
                    write(element, out);
                }
                out.write('e');
            } else if (value instanceof SortedMap<?, ?> map) {
                out.write('d');
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    write((String) entry.getKey(), out);
                    write(entry.getValue(), out);
                }
                out.write('e');
            } else {
                throw new IllegalArgumentException("Unsupported bencode type: " + value.getClass());
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e); // ByteArrayOutputStream never throws
        }
    }
}
