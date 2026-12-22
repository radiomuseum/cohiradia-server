package org.radiomuseum.cohiradia.server.services;

import io.quarkus.logging.Log;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.context.ManagedExecutor;
import org.radiomuseum.cohiradia.meta.descriptor.DescriptorRepository;
import org.radiomuseum.cohiradia.meta.descriptor.RecordingDescriptor;
import org.radiomuseum.cohiradia.meta.torrent.TorrentFile;
import org.radiomuseum.cohiradia.meta.utils.FileChecksums;
import org.radiomuseum.cohiradia.server.ApplicationConfiguration;
import org.radiomuseum.cohiradia.server.repositories.MetadataCache;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Computes CRC-32/SHA-256 for all recording parts in the background and persists them into the
 * descriptor.yaml files — the prerequisite for the resumable virtual-zip download. Incremental: a
 * part is skipped when its stored checksums are present and file size + mtime still match, so
 * re-runs after adding recordings only hash the new files. The initial run over the whole archive
 * reads every part once (hours for terabytes), hence fire-and-forget on the shared executor with
 * a single-flight guard.
 */
@ApplicationScoped
public class ChecksumIndexService {

    /** Filename of the pregenerated torrent next to the descriptor.yaml. */
    public static final String TORRENT_FILENAME = "recording.torrent";

    @Inject
    MetadataCache cache;

    @Inject
    ApplicationConfiguration config;

    @Inject
    DescriptorRepository descriptorRepository;

    @Inject
    ManagedExecutor executor;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private volatile String lastResult = "never run";

    /** Starts a background indexing run; returns false when one is already in flight. */
    public boolean start() {
        if (!running.compareAndSet(false, true)) {
            return false;
        }
        executor.submit(() -> {
            try {
                run();
            } finally {
                running.set(false);
            }
        });
        return true;
    }

    public boolean isRunning() {
        return running.get();
    }

    public String lastResult() {
        return lastResult;
    }

    void run() {
        Log.info("Checksum indexing started.");
        int indexed = 0;
        int skipped = 0;
        int failed = 0;
        for (var descriptor : cache.getAllDescriptors().toList()) {
            try {
                boolean checksums = indexDescriptor(descriptor);
                boolean torrent = config.torrentEnabled() && ensureTorrent(descriptor, checksums);
                if (checksums || torrent) {
                    indexed++;
                    Log.infof("Indexed recording %d (%s): checksums=%b, torrent=%b.",
                            descriptor.id(), descriptor.name(), checksums, torrent);
                } else {
                    skipped++;
                }
            } catch (Exception e) {
                failed++;
                Log.errorf(e, "Checksum indexing failed for recording %d.", descriptor.id());
            }
        }
        cache.reload();
        lastResult = "%d indexed, %d up to date, %d failed".formatted(indexed, skipped, failed);
        Log.infof("Checksum indexing finished: %s", lastResult);
    }

    /** Hashes all stale/missing parts of one recording; returns true when the descriptor changed. */
    private boolean indexDescriptor(RecordingDescriptor descriptor) throws IOException {
        boolean changed = false;
        for (var part : descriptor.parts()) {
            var file = new File(new File(descriptor.basePath()), part.name());
            if (!file.isFile()) {
                throw new IOException("Part file missing: " + part.name());
            }
            boolean fresh = part.hasChecksums()
                    && part.fileSizeBytes() == file.length()
                    && part.mtimeEpochMs() == file.lastModified();
            if (fresh) {
                continue;
            }
            var checksums = FileChecksums.compute(file.toPath());
            part.crc32(checksums.crc32())
                    .sha256(checksums.sha256())
                    .mtimeEpochMs(file.lastModified())
                    .fileSizeBytes(file.length());
            changed = true;
        }
        if (changed) {
            writeAtomically(descriptor);
        }
        return changed;
    }

    /**
     * (Re-)generates the pregenerated torrent next to the descriptor when parts changed or no
     * torrent exists yet. Reads all part files once (SHA-1 piece hashes); the web seed URL points
     * at {@code /files/ws/<id>/} so the HTTP server acts as initial seed.
     */
    private boolean ensureTorrent(RecordingDescriptor descriptor, boolean partsChanged) throws IOException {
        var directory = cache.getDescriptorDir(descriptor.id());
        if (directory == null) {
            throw new IOException("Unknown descriptor directory for recording " + descriptor.id());
        }
        var target = new File(directory, TORRENT_FILENAME);
        if (!partsChanged && target.exists()) {
            return false;
        }
        var webSeed = "%s/files/ws/%d/".formatted(config.publicBaseUrl(), descriptor.id());
        var announce = config.torrentAnnounce().filter(a -> !a.isBlank()).orElse(null);
        byte[] torrent = TorrentFile.generate(descriptor, TorrentFile.DEFAULT_PIECE_LENGTH, webSeed, announce);
        var tmp = new File(directory, TORRENT_FILENAME + ".tmp");
        Files.write(tmp.toPath(), torrent);
        Files.move(tmp.toPath(), target.toPath(),
                StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        return true;
    }

    /**
     * Writes descriptor.yaml via tmp file + atomic move so readers never see a torn file. The
     * target is the directory the descriptor was loaded from — directory names are not guaranteed
     * to equal the recording id.
     */
    private void writeAtomically(RecordingDescriptor descriptor) throws IOException {
        var directory = cache.getDescriptorDir(descriptor.id());
        if (directory == null) {
            throw new IOException("Unknown descriptor directory for recording " + descriptor.id());
        }
        var tmp = new File(directory, "descriptor.yaml.tmp");
        descriptorRepository.write(descriptor, tmp);
        Files.move(tmp.toPath(), directory.toPath().resolve("descriptor.yaml"),
                StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }
}
