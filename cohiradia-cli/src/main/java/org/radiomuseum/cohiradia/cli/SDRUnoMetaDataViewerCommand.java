package org.radiomuseum.cohiradia.cli;

import com.github.tomaslanger.chalk.Chalk;
import org.radiomuseum.cohiradia.meta.sdruno.Rf64Headers;
import org.radiomuseum.cohiradia.meta.sdruno.SdrUnoHeaders;
import picocli.CommandLine.Command;
import picocli.CommandLine.Parameters;

import java.io.File;
import java.util.concurrent.Callable;

@Command(name = "view", mixinStandardHelpOptions = true, version = "1.0",
        description = "Prints the SDRUno Meta Data Header to STDOUT. RF64 files (e.g. SDRconnect) are shown read-only.")
class SDRUnoMetaDataViewerCommand implements Callable<Integer> {

    @Parameters(index = "0", description = "The SDRUno WAVE file.")
    private File sdrUnoFile;

    @Override
    public Integer call() {
        if (Rf64Headers.isRf64(sdrUnoFile)) {
            return viewRf64();
        }
        SdrUnoHeaders headers;
        try {
            headers = SdrUnoHeaders.create(sdrUnoFile);
        } catch (RuntimeException e) {
            System.out.println(Chalk.on(e.getMessage()).red().bold().toString());
            return 1;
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

    private Integer viewRf64() {
        Rf64Headers headers;
        try {
            headers = Rf64Headers.create(sdrUnoFile);
        } catch (RuntimeException e) {
            System.out.println(Chalk.on(e.getMessage()).red().bold().toString());
            return 1;
        }
        System.out.println();
        System.out.println(Chalk.on("RF64 Header (read-only)").blue().bold().toString());
        System.out.println(Chalk.on("DS64").blue().bold().toString());
        System.out.println("riffSize=%d, dataSize=%d, sampleCount=%d"
                .formatted(headers.riffSize(), headers.dataSize(), headers.sampleCount()));
        System.out.println(Chalk.on("FMT").blue().bold().toString());
        System.out.println(headers.fmt());
        System.out.println(Chalk.on("AUXI").blue().bold().toString());
        if (headers.auxi() != null) {
            System.out.println(headers.auxi());
        } else {
            System.out.println("not present (SDRconnect writes no auxi chunk; start time and center frequency only exist in the filename)");
        }
        System.out.println(Chalk.on("DATA").blue().bold().toString());
        System.out.println("offset=%d, size=%d".formatted(headers.dataOffset(), headers.dataSize()));
        System.out.println();
        return 0;
    }

}