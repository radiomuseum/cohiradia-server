package org.radiomuseum.cohiradia.cli;

import com.github.tomaslanger.chalk.Chalk;
import org.radiomuseum.cohiradia.meta.sdruno.ForeignWavHeaders;
import org.radiomuseum.cohiradia.meta.sdruno.SdrUnoHeaders;
import picocli.CommandLine.Command;
import picocli.CommandLine.Parameters;

import java.io.File;
import java.util.concurrent.Callable;

@Command(name = "view", mixinStandardHelpOptions = true, version = "1.0",
        description = "Prints the SDRUno Meta Data Header to STDOUT. Foreign wavs (RF64/SDRconnect, SDR Console, ...) are shown read-only.")
class SDRUnoMetaDataViewerCommand implements Callable<Integer> {

    @Parameters(index = "0", description = "The SDRUno WAVE file.")
    private File sdrUnoFile;

    @Override
    public Integer call() {
        if (ForeignWavHeaders.isRf64(sdrUnoFile)) {
            return viewForeign(null);
        }
        SdrUnoHeaders headers;
        try {
            headers = SdrUnoHeaders.create(sdrUnoFile);
        } catch (RuntimeException e) {
            // Not the fixed SDRuno layout — maybe a foreign RIFF chunk set (SDR Console, ...).
            return viewForeign(e.getMessage());
        }
        System.out.println();
        System.out.println(Chalk.on("SDRUno Header").blue().bold().toString());
        System.out.println(Chalk.on("RIFF").blue().bold().toString());
        System.out.println(headers.riff());
        System.out.println(Chalk.on("FMT").blue().bold().toString());
        System.out.println(headers.fmt());
        System.out.println(Chalk.on("AUXI").blue().bold().toString());
        System.out.println(headers.auxi());
        System.out.println(Chalk.on("DATA").blue().bold().toString());
        System.out.println(headers.data());
        System.out.println();
        return 0;
    }

    /**
     * Read-only display via the chunk-scanning parser. {@code sdrUnoError} is the message of the
     * failed strict parse (null when the file was detected as RF64 up front) — shown so the user
     * still learns why the file is not a valid SDRuno wav.
     */
    private Integer viewForeign(String sdrUnoError) {
        ForeignWavHeaders headers;
        try {
            headers = ForeignWavHeaders.create(sdrUnoFile);
        } catch (RuntimeException e) {
            System.out.println(Chalk.on(sdrUnoError != null ? sdrUnoError : e.getMessage()).red().bold().toString());
            return 1;
        }
        System.out.println();
        if (sdrUnoError != null) {
            System.out.println(Chalk.on("No SDRuno header: " + sdrUnoError).yellow().toString());
        }
        System.out.println(Chalk.on(headers.format() + " Header (read-only)").blue().bold().toString());
        System.out.println(Chalk.on("SIZES").blue().bold().toString());
        System.out.println("riffSize=%d, dataSize=%d, sampleCount=%d"
                .formatted(headers.riffSize(), headers.dataSize(), headers.sampleCount()));
        System.out.println(Chalk.on("FMT").blue().bold().toString());
        System.out.println(headers.fmt());
        System.out.println(Chalk.on("AUXI").blue().bold().toString());
        if (headers.auxi() != null) {
            System.out.println(headers.auxi());
        } else {
            System.out.println("not present — start time and center frequency only exist in the filename");
        }
        System.out.println(Chalk.on("DATA").blue().bold().toString());
        System.out.println("offset=%d, size=%d".formatted(headers.dataOffset(), headers.dataSize()));
        System.out.println();
        return 0;
    }

}
