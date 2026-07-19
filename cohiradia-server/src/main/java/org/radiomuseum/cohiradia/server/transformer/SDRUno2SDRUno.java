package org.radiomuseum.cohiradia.server.transformer;

import io.quarkus.logging.Log;
import jakarta.enterprise.context.Dependent;
import jakarta.inject.Inject;
import org.radiomuseum.cohiradia.meta.descriptor.DescriptorRepository;
import org.radiomuseum.cohiradia.meta.descriptor.RecordingDescriptor;
import org.radiomuseum.cohiradia.meta.descriptor.RecordingPartDescriptor;
import org.radiomuseum.cohiradia.meta.sdruno.AuxiHeader;
import org.radiomuseum.cohiradia.meta.sdruno.SdrUnoHeaders;
import org.radiomuseum.cohiradia.meta.wav.HeaderUtils;
import org.radiomuseum.cohiradia.meta.wav.WavFilename;
import org.radiomuseum.cohiradia.meta.yaml.MetaData;
import org.radiomuseum.cohiradia.server.ApplicationConfiguration;

import java.io.File;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

import static io.quarkus.arc.ComponentsProvider.LOG;

@Dependent
public class SDRUno2SDRUno {

    @Inject
    ApplicationConfiguration config;

    @Inject
    DescriptorRepository repository;

    public void transformChecked(MetaData metaData) {
        try {
            if (metaData.getUri().endsWith(".wav")) {
                LOG.infof("Process [%s] with URI [%s].", metaData.getId(), metaData.getUri());
                transform(metaData);
            } else {
                LOG.infof("Skip [%s] with URI [%s].", metaData.getId(), metaData.getUri());
            }
        } catch (RuntimeException | IOException e) {
            Log.error("Could not execute transformation.", e);
        }
    }

    public void transform(MetaData metadata) throws IOException {
        String firstWavName = metadata.getUri();
        var wavSrcFile = checkWaveFile(config.basePathStorage(), firstWavName);
        var wavSrcDir = wavSrcFile.getParentFile();

        var wavFilename = WavFilename.parse(wavSrcFile.getName());
        var header = SdrUnoHeaders.create(wavSrcFile);
        RecordingDescriptor descriptor = createDescriptor(wavSrcDir, header, wavFilename, metadata.getId());

        List<File> filesToProcess = new ArrayList<>();
        filesToProcess.add(wavSrcFile);
        descriptor.parts().add(createPartDescriptor(wavSrcFile, header.auxi()));

        String nextFilename;
        while (!(nextFilename = removePath(header.auxi().nextfilename().trim())).isBlank()) {
            Log.infof("Next filename: %s", nextFilename);
            var nextFile = new File(wavSrcDir, nextFilename);
            if (!nextFile.exists()) {
                repairDanglingTailReference(wavSrcDir, wavSrcFile, nextFilename, wavFilename.prefix(), filesToProcess);
                break;
            }
            wavSrcFile = nextFile;
            header = SdrUnoHeaders.create(wavSrcFile);
            descriptor.parts().add(createPartDescriptor(wavSrcFile, header.auxi()));
            filesToProcess.add(wavSrcFile);
        }
        writeFilesToTarget(descriptor, filesToProcess);
    }

    /**
     * A dangling next-filename reference is repairable only when it sits in the LAST file of the
     * series: every wav file of the series that exists on disk is already part of the walked
     * chain, so the missing file lies beyond the end (SDRuno pre-writes the next name before the
     * recording stops). Then the reference is cleared surgically and the import continues. If
     * series files exist that the chain never reached, a part in the MIDDLE is missing — clearing
     * would silently truncate the recording, so the import still aborts.
     */
    private void repairDanglingTailReference(File wavSrcDir, File tailFile, String missing, String prefix,
                                             List<File> chain) throws IOException {
        var unreachable = unreachableSeriesFiles(wavSrcDir, prefix, chain);
        if (!unreachable.isEmpty()) {
            Log.errorf("Referenced WAVE file [%s] does not exist and the chain break is not at the end — "
                    + "unreachable series files: %s. Abort.", missing, unreachable);
            throw new IllegalArgumentException(
                    "WAVE chain broken in the middle: missing [%s], unreachable %s".formatted(missing, unreachable));
        }
        Log.warnf("Referenced WAVE file [%s] does not exist, but [%s] is the last file of the series — "
                + "clearing the dangling next-filename reference.", missing, tailFile.getName());
        HeaderUtils.clearNextFilename(tailFile);
    }

    /** Series files (same parsed prefix) on disk that the walked chain did not reach. */
    static List<String> unreachableSeriesFiles(File wavSrcDir, String prefix, List<File> chain) {
        var chainNames = chain.stream().map(File::getName).collect(Collectors.toSet());
        return Arrays.stream(Objects.requireNonNull(wavSrcDir.listFiles((dir, name) -> name.endsWith(".wav"))))
                .map(File::getName)
                .filter(name -> !chainNames.contains(name))
                .filter(name -> prefix.equals(WavFilename.parse(name).prefix()))
                .sorted()
                .toList();
    }

    private RecordingDescriptor createDescriptor(File wavSrcDir, SdrUnoHeaders header, WavFilename wavFilename, int id) {
        return RecordingDescriptor.builder()
                .id(id)
                .basePath(wavSrcDir.getAbsolutePath())
                .name(wavFilename.prefix())
                .centerFrequency(header.auxi().centerFreq())
                .sampleRate(header.fmt().nSamplesPerSec())
                .startDate(header.auxi().startTime()).build();
    }

    private File checkWaveFile(File basePath, String name) {
        var wavFile = new File(basePath, name);
        if (!wavFile.exists()) {
            Log.errorf("Referenced WAVE file [%s] does not exist. Abort.", wavFile.getAbsolutePath());
            throw new IllegalArgumentException("WAVE file does not exist.");
        }
        return wavFile;
    }

    private void writeFilesToTarget(RecordingDescriptor descriptor, List<File> filesToCopy) throws IOException {

        var descriptorPath = new File(config.basePathDescriptor(), Integer.toString(descriptor.id()));
        Log.info(descriptorPath.mkdirs());
        var descriptorFile = new File(descriptorPath, "descriptor.yaml");

        if (!descriptorFile.exists()) {
            for (File src : filesToCopy) {
                Log.infof("Copy file: %s", src.getAbsolutePath());
                fixNextFilenameIfNecessary(src);
            }
            repository.write(descriptor, descriptorFile);
        } else {
            Log.infof("Skip file [%s]. Target exists already.", descriptorFile.getAbsolutePath());
        }
    }

    private void fixNextFilenameIfNecessary(File target) throws IOException {
        var header = SdrUnoHeaders.create(target);
        var auxi = header.auxi();
        var shorten = removePath(auxi.nextfilename());
        if (!shorten.equals(auxi.nextfilename())) {
            header.auxi().nextfilename(shorten);
            HeaderUtils.replaceHeader(header, target);
        }
    }

    private String removePath(String s) {
        if (s == null) {
            return "";
        }
        if (s.contains("/")) {
            return s.substring(s.lastIndexOf("/") + 1);
        }
        if (s.contains("\\")) {
            return s.substring(s.lastIndexOf("\\") + 1);
        }
        return s;
    }

    private RecordingPartDescriptor createPartDescriptor(File wavFile, AuxiHeader auxiHeader) {
        if (auxiHeader.startTime() == null || auxiHeader.stopTime() == null) {
            throw new IllegalStateException(
                    "Invalid auxi start/stop time in [%s] — repair with 'sdruno-repair-times' first."
                            .formatted(wavFile.getName()));
        }
        var duration = Duration.between(auxiHeader.startTime(), auxiHeader.stopTime());
        return RecordingPartDescriptor.builder()
                .name(wavFile.getName())
                .duration(duration.toMillis())
                .startDate(auxiHeader.startTime())
                .size(wavFile.length())
                .build();
    }

}
