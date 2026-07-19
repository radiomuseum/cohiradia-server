package org.radiomuseum.cohiradia.meta.utils;

import lombok.Synchronized;

import java.nio.charset.StandardCharsets;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.Arrays;


public class ByteArrayBuilder {

    private final byte[] data;
    private int pointer;

    private ByteArrayBuilder(int size) {
        this.data = new byte[size];
        this.pointer = 0;
    }

    public static ByteArrayBuilder create(int size) {
        return new ByteArrayBuilder(size);
    }

    @Synchronized
    public ByteArrayBuilder append(int value) {
        System.arraycopy(ByteUtils.intToByte(value), 0, data, pointer, 4);
        pointer += 4;
        return this;
    }

    /**
     * Appends the value as 4-byte little-endian DWORD (the WAV headers only know 32-bit sizes).
     * Rejects values outside the unsigned 32-bit range instead of silently truncating them.
     */
    @Synchronized
    public ByteArrayBuilder append(long value) {
        System.arraycopy(ByteUtils.longToBytes(value), 0, data, pointer, 4);
        pointer += 4;
        return this;
    }

    @Synchronized
    public ByteArrayBuilder append(short value) {
        System.arraycopy(ByteUtils.shortToByte(value), 0, data, pointer, 2);
        pointer += 2;
        return this;
    }

    @Synchronized
    public ByteArrayBuilder append(String value) {
        byte[] src = value.getBytes(StandardCharsets.UTF_8);
        System.arraycopy(src, 0, data, pointer, src.length);
        pointer += src.length;
        return this;
    }

    /** Appends the string as UTF-8 bytes, zero-padded to exactly {@code length} bytes. */
    @Synchronized
    public ByteArrayBuilder append(String value, int length) {
        var result = new byte[length];
        Arrays.fill(result, (byte) ('\0'));
        if (value != null) {
            byte[] src = value.getBytes(StandardCharsets.UTF_8);
            if (src.length > length) {
                throw new IllegalArgumentException(
                        "String needs %d bytes but the field only holds %d: %s".formatted(src.length, length, value));
            }
            System.arraycopy(src, 0, result, 0, src.length);
        }
        System.arraycopy(result, 0, data, pointer, result.length);
        pointer += result.length;
        return this;
    }

    @Synchronized
    public ByteArrayBuilder append(byte[] bytes) {
        System.arraycopy(bytes, 0, data, pointer, bytes.length);
        pointer += bytes.length;
        return this;
    }

    /**
     * Appends the timestamp as Windows SYSTEMTIME (8 shorts). The auxi chunk stores UTC, so the
     * value is normalized first — writing the wall clock of an arbitrary zone would shift the
     * recording time by its offset when read back. SYSTEMTIME counts Sunday as 0, Java as 7.
     */
    @Synchronized
    public ByteArrayBuilder append(ZonedDateTime value) {
        if (value == null) {
            // Unknown/corrupt time (lenient auxi parsing) — serialize as zeroed SYSTEMTIME.
            for (int i = 0; i < 8; i++) {
                append((short) 0);
            }
            return this;
        }
        var utc = value.withZoneSameInstant(ZoneOffset.UTC);
        append((short) utc.getYear());
        append((short) utc.getMonth().getValue());
        append((short) (utc.getDayOfWeek().getValue() % 7));
        append((short) utc.getDayOfMonth());
        append((short) utc.getHour());
        append((short) utc.getMinute());
        append((short) utc.getSecond());
        append((short) ((utc.getNano() / 1_000_000)));
        return this;
    }

    public byte[] toByteArray() {
        return data;
    }

}
