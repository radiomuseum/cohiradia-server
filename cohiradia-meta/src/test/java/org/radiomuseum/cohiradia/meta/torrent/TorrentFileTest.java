package org.radiomuseum.cohiradia.meta.torrent;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.radiomuseum.cohiradia.meta.descriptor.RecordingDescriptor;
import org.radiomuseum.cohiradia.meta.descriptor.RecordingPartDescriptor;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The generated torrent must be structurally correct bencode with piece hashes that match SHA-1
 * over the concatenated part contents — that is what BitTorrent clients verify against, byte for
 * byte, when downloading from the web seed.
 */
class TorrentFileTest {

    private static final int PIECE_LENGTH = 32 * 1024;

    @TempDir
    Path tmp;

    private RecordingDescriptor descriptor;
    private byte[] concatenated;

    @BeforeEach
    void createRecording() throws IOException {
        var random = new Random(99);
        descriptor = RecordingDescriptor.builder().id(7).name("TEST REC").basePath(tmp.toString()).build();
        var all = new ByteArrayOutputStream();
        int[] sizes = {PIECE_LENGTH + 1234, 2 * PIECE_LENGTH, 777}; // piece borders inside and across files
        for (int i = 0; i < sizes.length; i++) {
            var bytes = new byte[sizes[i]];
            random.nextBytes(bytes);
            Files.write(tmp.resolve("part" + i + ".wav"), bytes);
            all.writeBytes(bytes);
            descriptor.parts().add(RecordingPartDescriptor.builder()
                    .name("part" + i + ".wav").size(sizes[i]).build());
        }
        concatenated = all.toByteArray();
    }

    @Test
    void torrentStructureAndPieceHashesAreCorrect() throws Exception {
        var torrent = TorrentFile.generate(descriptor, PIECE_LENGTH, "https://example.org/files/ws/7/", null);

        var root = (Map<String, Object>) new Parser(torrent).next();
        assertThat(root).doesNotContainKey("announce");
        assertThat(new String((byte[]) ((List<?>) root.get("url-list")).get(0), StandardCharsets.UTF_8))
                .isEqualTo("https://example.org/files/ws/7/");

        var info = (Map<String, Object>) root.get("info");
        assertThat(new String((byte[]) info.get("name"), StandardCharsets.UTF_8)).isEqualTo("TEST_REC");
        assertThat(info.get("piece length")).isEqualTo((long) PIECE_LENGTH);

        var files = (List<?>) info.get("files");
        assertThat(files).hasSize(3);
        var first = (Map<String, Object>) files.get(0);
        assertThat(first.get("length")).isEqualTo((long) (PIECE_LENGTH + 1234));
        assertThat(new String((byte[]) ((List<?>) first.get("path")).get(0), StandardCharsets.UTF_8))
                .isEqualTo("part0.wav");

        assertThat((byte[]) info.get("pieces")).isEqualTo(expectedPieces());
    }

    @Test
    void generationIsDeterministic() throws Exception {
        var first = TorrentFile.generate(descriptor, PIECE_LENGTH, "https://example.org/ws/", null);
        var second = TorrentFile.generate(descriptor, PIECE_LENGTH, "https://example.org/ws/", null);
        assertThat(second).isEqualTo(first);
    }

    @Test
    void announceIsIncludedWhenConfigured() throws Exception {
        var torrent = TorrentFile.generate(descriptor, PIECE_LENGTH, "https://example.org/ws/", "https://tracker.example/announce");
        var root = (Map<String, Object>) new Parser(torrent).next();
        assertThat(new String((byte[]) root.get("announce"), StandardCharsets.UTF_8))
                .isEqualTo("https://tracker.example/announce");
    }

    /** SHA-1 per piece over the concatenated stream, computed independently of the generator. */
    private byte[] expectedPieces() throws Exception {
        var sha1 = MessageDigest.getInstance("SHA-1");
        var out = new ByteArrayOutputStream();
        for (int offset = 0; offset < concatenated.length; offset += PIECE_LENGTH) {
            sha1.update(concatenated, offset, Math.min(PIECE_LENGTH, concatenated.length - offset));
            out.writeBytes(sha1.digest());
        }
        return out.toByteArray();
    }

    /** Minimal bencode reader for assertions: dicts as maps, byte strings as byte[], ints as Long. */
    private static final class Parser {
        private final byte[] data;
        private int pos;

        Parser(byte[] data) {
            this.data = data;
        }

        Object next() {
            char c = (char) data[pos];
            if (c == 'd') {
                pos++;
                var map = new LinkedHashMap<String, Object>();
                while (data[pos] != 'e') {
                    var key = new String((byte[]) next(), StandardCharsets.UTF_8);
                    map.put(key, next());
                }
                pos++;
                return map;
            }
            if (c == 'l') {
                pos++;
                var list = new ArrayList<>();
                while (data[pos] != 'e') {
                    list.add(next());
                }
                pos++;
                return list;
            }
            if (c == 'i') {
                int end = indexOf('e');
                var value = Long.parseLong(new String(data, pos + 1, end - pos - 1, StandardCharsets.US_ASCII));
                pos = end + 1;
                return value;
            }
            int colon = indexOf(':');
            int length = Integer.parseInt(new String(data, pos, colon - pos, StandardCharsets.US_ASCII));
            var bytes = new byte[length];
            System.arraycopy(data, colon + 1, bytes, 0, length);
            pos = colon + 1 + length;
            return bytes;
        }

        private int indexOf(char c) {
            int i = pos;
            while (data[i] != c) {
                i++;
            }
            return i;
        }
    }
}
