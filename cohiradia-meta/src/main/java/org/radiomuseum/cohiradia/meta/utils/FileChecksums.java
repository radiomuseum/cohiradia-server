package org.radiomuseum.cohiradia.meta.utils;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.zip.CRC32;

/**
 * Computes CRC-32 and SHA-256 of a file in a single sequential read pass (the files are ~2 GB, so
 * one pass instead of two halves the indexing time). Formats match the descriptor conventions:
 * CRC-32 as 8 uppercase hex chars, SHA-256 as 64 lowercase hex chars.
 */
public final class FileChecksums {

    private static final int BUFFER_SIZE = 1 << 20;

    public record Checksums(String crc32, String sha256) {
    }

    private FileChecksums() {
    }

    public static Checksums compute(Path file) throws IOException {
        var crc = new CRC32();
        var sha = sha256();
        try (InputStream in = Files.newInputStream(file)) {
            byte[] buffer = new byte[BUFFER_SIZE];
            int read;
            while ((read = in.read(buffer)) >= 0) {
                crc.update(buffer, 0, read);
                sha.update(buffer, 0, read);
            }
        }
        return new Checksums(crc32Hex(crc.getValue()), HexFormat.of().formatHex(sha.digest()));
    }

    public static String crc32Hex(long crc) {
        return "%08X".formatted(crc);
    }

    public static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }
}
