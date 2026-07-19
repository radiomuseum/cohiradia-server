package org.radiomuseum.cohiradia.cli;

import com.github.tomaslanger.chalk.Chalk;
import org.radiomuseum.cohiradia.meta.descriptor.DescriptorRepositoryImpl;
import org.radiomuseum.cohiradia.meta.descriptor.RecordingDescriptor;
import org.radiomuseum.cohiradia.meta.yaml.YamlRepository;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Parameters;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Callable;

/**
 * Migrates metadata YAMLs whose {@code uri} still points at the .dat file to the first wav part of
 * the recording (taken from the descriptor — the authoritative part order). Edits are surgical:
 * only the {@code uri:} line is replaced, every other byte of the YAML stays untouched, so the
 * diff in the git-managed metadata repository is minimal. The file is parsed before (id/uri) and
 * after (well-formed, new uri present) the edit, and the target wav must exist in storage.
 */
@Command(name = "yaml-uri-to-wav", mixinStandardHelpOptions = true, version = "1.0",
        description = "Point metadata YAML uris at the first wav part instead of the .dat file.")
class YAMLUriToWavCommand implements Callable<Integer> {

    @Parameters(index = "0", description = "The directory of YAML files.")
    private File yamlDirectory;

    @Parameters(index = "1", description = "The descriptor base directory (subdirectories with descriptor.yaml).")
    private File descriptorBase;

    @Parameters(index = "2", description = "The storage base directory (uris resolve against it).")
    private File storageBase;

    @CommandLine.Option(
            names = "--dry-run",
            description = "Nur prüfen und melden, nichts schreiben."
    )
    private boolean dryRun;

    @Override
    public Integer call() throws Exception {
        System.out.println();
        System.out.println(Chalk.on("YAML uri -> wav" + (dryRun ? " (dry run)" : "")).blue().bold().toString());

        if (!isDirectory(yamlDirectory) || !isDirectory(descriptorBase) || !isDirectory(storageBase)) {
            System.out.println(Chalk.on("All three parameters must be existing directories. Abort.").red().bold().toString());
            return 1;
        }

        var descriptors = loadDescriptorsById();
        var repository = new YamlRepository();

        int ok = 0;
        int migrated = 0;
        int errors = 0;
        for (var file : Objects.requireNonNull(yamlDirectory.listFiles(YamlRepository::isYaml))) {
            try {
                var metaData = repository.read2(file);
                var uri = metaData.getUri();
                if (uri == null || uri.isBlank()) {
                    throw new IllegalStateException("uri is missing");
                }
                if (uri.endsWith(".wav")) {
                    ok++;
                    System.out.println(Chalk.on("OK      ").green().toString() + file.getName());
                    continue;
                }
                if (!uri.endsWith(".dat")) {
                    throw new IllegalStateException("uri is neither .wav nor .dat: " + uri);
                }

                var newUri = firstWavUri(descriptors, metaData.getId(), uri);
                var wavFile = new File(storageBase, newUri);
                if (!wavFile.isFile()) {
                    throw new IllegalStateException("first wav part does not exist in storage: " + newUri);
                }

                migrated++;
                var label = dryRun ? "CHANGE? " : "CHANGE  ";
                System.out.println(Chalk.on(label).yellow().bold().toString() + file.getName()
                        + "  [" + uri + " -> " + newUri + "]");
                if (!dryRun) {
                    replaceUriLine(file, newUri);
                    var check = repository.read2(file); // must still parse and carry the new uri
                    if (!newUri.equals(check.getUri())) {
                        throw new IllegalStateException("verification failed, uri is now: " + check.getUri());
                    }
                }
            } catch (Exception e) {
                errors++;
                System.out.println(Chalk.on("ERROR   ").red().bold().toString() + file.getName() + "  " + e.getMessage());
            }
        }

        System.out.println();
        System.out.printf("%d ok, %d %s, %d errors%n", ok, migrated, dryRun ? "would change" : "changed", errors);
        return errors > 0 ? 1 : 0;
    }

    /** The new uri: the descriptor's first part name, in the same storage directory as the old uri. */
    private static String firstWavUri(Map<Integer, RecordingDescriptor> descriptors, int id, String oldUri) {
        var descriptor = descriptors.get(id);
        if (descriptor == null) {
            throw new IllegalStateException("no descriptor found for id " + id);
        }
        if (descriptor.parts().isEmpty()) {
            throw new IllegalStateException("descriptor of id " + id + " has no parts");
        }
        var firstPart = descriptor.parts().get(0).name();
        int lastSlash = oldUri.lastIndexOf('/');
        return lastSlash < 0 ? firstPart : oldUri.substring(0, lastSlash + 1) + firstPart;
    }

    /** Replaces exactly the top-level {@code uri:} line; every other byte of the file is kept. */
    private static void replaceUriLine(File file, String newUri) throws Exception {
        var lines = Files.readAllLines(file.toPath(), StandardCharsets.UTF_8);
        var result = new ArrayList<String>(lines.size());
        int replaced = 0;
        for (var line : lines) {
            if (line.matches("^uri:\\s.*")) {
                result.add("uri: \"" + newUri + "\"");
                replaced++;
            } else {
                result.add(line);
            }
        }
        if (replaced != 1) {
            throw new IllegalStateException("expected exactly one top-level uri line, found " + replaced);
        }
        Files.write(file.toPath(), (String.join("\n", result) + "\n").getBytes(StandardCharsets.UTF_8));
    }

    private Map<Integer, RecordingDescriptor> loadDescriptorsById() {
        var repository = new DescriptorRepositoryImpl();
        var result = new HashMap<Integer, RecordingDescriptor>();
        for (var dir : Objects.requireNonNull(descriptorBase.listFiles(File::isDirectory))) {
            try {
                var descriptor = repository.readDescriptorInPath(dir);
                result.put(descriptor.id(), descriptor);
            } catch (Exception e) {
                // directory without (readable) descriptor — skip it, but say why
                System.out.println(Chalk.on("SKIP    ").toString() + dir.getName() + "  (" + e.getMessage() + ")");
            }
        }
        return result;
    }

    private static boolean isDirectory(File file) {
        return file != null && file.isDirectory();
    }
}
