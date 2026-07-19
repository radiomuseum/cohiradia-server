package org.radiomuseum.cohiradia.meta.torrent;

import org.radiomuseum.cohiradia.meta.descriptor.RecordingDescriptor;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;

/**
 * Builds a BitTorrent v1 metainfo file (BEP 3) for a recording: multi-file layout
 * {@code <name>/<part>.wav}, SHA-1 piece hashes over the concatenated part contents, and a
 * GetRight-style web seed URL (BEP 19, {@code url-list}) so the HTTP server itself acts as the
 * initial seed — no dedicated seeder process needed. Output is deterministic for unchanged files
 * (creation date derives from the part mtimes), so regeneration keeps the same infohash and swarm.
 *
 * <p>Generation reads every part file once (SHA-1 pieces cannot be derived from the stored
 * per-part checksums), so it runs in the async indexer, not per HTTP request.
 */
public final class TorrentFile {

    /** 4 MiB pieces — reasonable piece count for multi-gigabyte recordings. */
    public static final int DEFAULT_PIECE_LENGTH = 4 * 1024 * 1024;

    private TorrentFile() {
    }

    /** Torrent (and download folder) name: the recording name, sanitized like the zip folder. */
    public static String name(RecordingDescriptor descriptor) {
        var name = descriptor.name();
        return name == null || name.isBlank() ? "recording" : name.replaceAll("[^A-Za-z0-9._-]", "_");
    }

    /**
     * Generates the bencoded torrent. {@code webSeedBaseUrl} must end with a slash; clients append
     * {@code <name>/<file>} to it (BEP 19 multi-file resolution). {@code announce} may be null for
     * a trackerless torrent (clients use DHT/PEX; the web seed works regardless).
     */
    public static byte[] generate(RecordingDescriptor descriptor, int pieceLength, String webSeedBaseUrl,
                                  String announce) throws IOException {
        var files = new ArrayList<Object>();
        long creationDateSeconds = 0;
        for (var part : descriptor.parts()) {
            var file = partPath(descriptor, part.name());
            var entry = new TreeMap<String, Object>();
            entry.put("length", Files.size(file));
            entry.put("path", List.of(part.name()));
            files.add(entry);
            creationDateSeconds = Math.max(creationDateSeconds, file.toFile().lastModified() / 1000);
        }

        var info = new TreeMap<String, Object>();
        info.put("files", files);
        info.put("name", name(descriptor));
        info.put("piece length", pieceLength);
        info.put("pieces", hashPieces(descriptor, pieceLength));

        var root = new TreeMap<String, Object>();
        if (announce != null && !announce.isBlank()) {
            root.put("announce", announce);
        }
        root.put("creation date", creationDateSeconds);
        root.put("info", info);
        root.put("url-list", List.of(webSeedBaseUrl));
        return Bencode.encode(root);
    }

    /** SHA-1 of every {@code pieceLength} block of the concatenated part contents (last one short). */
    private static byte[] hashPieces(RecordingDescriptor descriptor, int pieceLength) throws IOException {
        var pieces = new ByteArrayOutputStream();
        var sha1 = sha1();
        int pieceFill = 0;
        byte[] buffer = new byte[1 << 20];
        for (var part : descriptor.parts()) {
            try (var in = Files.newInputStream(partPath(descriptor, part.name()))) {
                int read;
                while ((read = in.read(buffer)) >= 0) {
                    int offset = 0;
                    while (offset < read) {
                        int chunk = Math.min(read - offset, pieceLength - pieceFill);
                        sha1.update(buffer, offset, chunk);
                        offset += chunk;
                        pieceFill += chunk;
                        if (pieceFill == pieceLength) {
                            pieces.writeBytes(sha1.digest());
                            pieceFill = 0;
                        }
                    }
                }
            }
        }
        if (pieceFill > 0) {
            pieces.writeBytes(sha1.digest());
        }
        return pieces.toByteArray();
    }

    private static Path partPath(RecordingDescriptor descriptor, String name) {
        return Path.of(descriptor.basePath(), name);
    }

    private static MessageDigest sha1() {
        try {
            return MessageDigest.getInstance("SHA-1");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-1 not available", e);
        }
    }
}
