package org.radiomuseum.cohiradia.meta.sdruno;

import java.nio.charset.StandardCharsets;

/**
 * RIFF chunk/format tags are 4 ASCII bytes at fixed positions. Every header parser validates its
 * tag up front: the SDRuno layout is parsed at fixed offsets, so reading a non-SDRuno wav (rcvr
 * chunks from SDR Console, extended fmt, ...) must fail with a clear message instead of silently
 * yielding garbage field values. Tags are decoded as ISO-8859-1 — it maps every byte to a
 * character, so unexpected bytes stay inspectable in the error message.
 */
final class ChunkTag {

    private ChunkTag() {
    }

    static String require(byte[] header, int offset, String expected) {
        var tag = new String(header, offset, 4, StandardCharsets.ISO_8859_1);
        if (!expected.equals(tag)) {
            throw new IllegalArgumentException("Not an SDRuno wav header: expected chunk tag '%s', found '%s'."
                    .formatted(expected, printable(tag)));
        }
        return tag;
    }

    private static String printable(String tag) {
        var result = new StringBuilder();
        for (char c : tag.toCharArray()) {
            if (c >= 0x20 && c < 0x7f) {
                result.append(c);
            } else {
                result.append("\\x%02x".formatted((int) c));
            }
        }
        return result.toString();
    }
}
