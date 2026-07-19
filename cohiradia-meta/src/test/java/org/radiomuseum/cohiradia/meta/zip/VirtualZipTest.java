package org.radiomuseum.cohiradia.meta.zip;

import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.radiomuseum.cohiradia.meta.descriptor.RecordingDescriptor;
import org.radiomuseum.cohiradia.meta.descriptor.RecordingPartDescriptor;
import org.radiomuseum.cohiradia.meta.utils.FileChecksums;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.zip.ZipFile;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Verifies the virtual zip against real zip tooling and byte-exact range semantics: the archive
 * must be readable by {@link ZipFile}, and every possible byte range must be identical to the
 * corresponding slice of the full stream — that equivalence is what makes resume safe.
 */
class VirtualZipTest {

    @TempDir
    Path tmp;

    private RecordingDescriptor descriptor;
    private byte[] part1Bytes;
    private byte[] part2Bytes;
    private byte[] part3Bytes;

    @BeforeEach
    void createRecording() throws Exception {
        var random = new Random(4711);
        part1Bytes = randomBytes(random, 100);
        part2Bytes = randomBytes(random, 257);
        part3Bytes = randomBytes(random, 33);
        descriptor = RecordingDescriptor.builder()
                .id(42)
                .name("TEST REC")   // space exercises the folder sanitizer
                .basePath(tmp.toString())
                .build();
        descriptor.parts().add(part(tmp, "part1.wav", part1Bytes));
        descriptor.parts().add(part(tmp, "part2.wav", part2Bytes));
        descriptor.parts().add(part(tmp, "part3.wav", part3Bytes));
    }

    @Test
    void notReadyWithoutChecksums() {
        descriptor.parts().get(1).crc32(null);
        assertThat(VirtualZip.isReady(descriptor)).isFalse();
        Assertions.assertThatThrownBy(() -> VirtualZip.of(descriptor))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void fullStreamHasExactlyTotalSizeBytes() throws Exception {
        var zip = VirtualZip.of(descriptor);
        assertThat(fullBytes(zip)).hasSize((int) zip.totalSize());
    }

    @Test
    void archiveIsReadableByRealZipTooling() throws Exception {
        var zip = VirtualZip.of(descriptor);
        var file = tmp.resolve("out.zip");
        Files.write(file, fullBytes(zip));

        try (var zf = new ZipFile(file.toFile())) {
            assertThat(zf.size()).isEqualTo(4);

            var sums = zf.getEntry("TEST_REC/SHA256SUMS.txt");
            assertThat(sums).isNotNull();
            var sumsContent = new String(zf.getInputStream(sums).readAllBytes(), StandardCharsets.UTF_8);
            assertThat(sumsContent).isEqualTo(
                    descriptor.parts().get(0).sha256() + "  part1.wav\n"
                            + descriptor.parts().get(1).sha256() + "  part2.wav\n"
                            + descriptor.parts().get(2).sha256() + "  part3.wav\n");

            assertThat(zf.getInputStream(zf.getEntry("TEST_REC/part1.wav")).readAllBytes()).isEqualTo(part1Bytes);
            assertThat(zf.getInputStream(zf.getEntry("TEST_REC/part2.wav")).readAllBytes()).isEqualTo(part2Bytes);
            assertThat(zf.getInputStream(zf.getEntry("TEST_REC/part3.wav")).readAllBytes()).isEqualTo(part3Bytes);

            var entry = zf.getEntry("TEST_REC/part2.wav");
            assertThat(entry.getSize()).isEqualTo(part2Bytes.length);
            assertThat(FileChecksums.crc32Hex(entry.getCrc())).isEqualTo(descriptor.parts().get(1).crc32());
        }
    }

    @Test
    void everyRangeMatchesTheFullStreamSlice() throws Exception {
        var zip = VirtualZip.of(descriptor);
        var full = fullBytes(zip);
        long total = zip.totalSize();

        // Deterministic edge cases: single bytes, segment borders, tail-only, cross-segment.
        var edges = new long[][]{
                {0, 0}, {total - 1, total - 1}, {0, total - 1},
                {0, 29}, {29, 30}, {30, 100}, {total - 22, total - 1}, {total - 99, total - 1}
        };
        for (var edge : edges) {
            assertRange(zip, full, edge[0], edge[1]);
        }

        var random = new Random(42);
        for (int i = 0; i < 500; i++) {
            long from = random.nextLong(total);
            long to = from + random.nextLong(total - from);
            assertRange(zip, full, from, to);
        }
    }

    @Test
    void staleSourceAbortsTheStream() throws Exception {
        var zip = VirtualZip.of(descriptor);
        Files.write(tmp.resolve("part2.wav"), new byte[257]); // same size, new mtime/content
        assertThat(tmp.resolve("part2.wav").toFile().setLastModified(System.currentTimeMillis() + 5000)).isTrue();

        Assertions.assertThatThrownBy(() -> fullBytes(zip))
                .isInstanceOf(StaleSourceException.class);
    }

    @Test
    void etagIsStableAndChangesWithContentIdentity() {
        var first = VirtualZip.of(descriptor).etag();
        assertThat(VirtualZip.of(descriptor).etag()).isEqualTo(first);
        assertThat(first).startsWith("\"z1-").endsWith("\"").hasSize(37); // " + z1- + 32 hex + "

        descriptor.parts().get(0).crc32("00000000");
        assertThat(VirtualZip.of(descriptor).etag()).isNotEqualTo(first);
    }

    @Test
    void filenameAndLastModifiedDeriveFromTheDescriptor() {
        var zip = VirtualZip.of(descriptor);
        assertThat(zip.filename()).isEqualTo("test_rec.zip");
        long expected = descriptor.parts().stream().mapToLong(RecordingPartDescriptor::mtimeEpochMs).max().orElseThrow();
        assertThat(zip.lastModifiedEpochMs()).isEqualTo(expected - expected % 1000);
    }

    // ---------- helpers ----------

    private static RecordingPartDescriptor part(Path dir, String name, byte[] bytes) throws IOException {
        var file = dir.resolve(name);
        Files.write(file, bytes);
        var checksums = FileChecksums.compute(file);
        return RecordingPartDescriptor.builder()
                .name(name)
                .size(bytes.length)
                .crc32(checksums.crc32())
                .sha256(checksums.sha256())
                .mtimeEpochMs(file.toFile().lastModified())
                .fileSizeBytes((long) bytes.length)
                .build();
    }

    private static byte[] randomBytes(Random random, int size) {
        var bytes = new byte[size];
        random.nextBytes(bytes);
        return bytes;
    }

    private static byte[] fullBytes(VirtualZip zip) throws IOException {
        var out = new ByteArrayOutputStream();
        zip.write(0, zip.totalSize() - 1, out);
        return out.toByteArray();
    }

    private static void assertRange(VirtualZip zip, byte[] full, long from, long to) throws IOException {
        var out = new ByteArrayOutputStream();
        zip.write(from, to, out);
        assertThat(out.toByteArray())
                .as("range %d-%d", from, to)
                .isEqualTo(Arrays.copyOfRange(full, (int) from, (int) to + 1));
    }
}
