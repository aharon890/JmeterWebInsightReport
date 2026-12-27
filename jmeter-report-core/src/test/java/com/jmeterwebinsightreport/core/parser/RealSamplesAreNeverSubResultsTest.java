package com.jmeterwebinsightreport.core.parser;

import com.jmeterwebinsightreport.core.model.ReportData;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Results files with samplers of the plan named like a page's sub-results. One taken for a sub-result is lost to every
 * total, and a failed one turns a FAIL into a PASS.
 */
class RealSamplesAreNeverSubResultsTest {

    private static final String THREADS = ",grpThreads,allThreads";
    private static final long T0 = 1_798_340_000_000L;

    @TempDir
    Path dir;

    private final List<String> rows = new ArrayList<>();
    private String thread = "Users 1-1";
    private String counts = ",2,2";

    private void row(long at, long elapsed, String label, String message, boolean passed) {
        rows.add((T0 + at) + "," + elapsed + "," + label + "," + (passed ? "200" : "500") + ",\"" + message + "\"," + thread
                + ",text," + passed + ",,100,50" + counts + ",null,0,0,0");
    }

    private void passes(long at, long elapsed, String label) {
        row(at, elapsed, label, "OK", true);
    }

    private void fails(long at, long elapsed, String label) {
        row(at, elapsed, label, "Error", false);
    }

    private void theFileCounts(long samples, long errors) throws IOException {
        String header = "timeStamp,elapsed,label,responseCode,responseMessage,threadName,dataType,success,failureMessage,"
                + "bytes,sentBytes" + (counts.isEmpty() ? "" : THREADS) + ",URL,Latency,IdleTime,Connect\n";
        Path file = Files.writeString(dir.resolve("results.jtl"), header + String.join("\n", rows) + "\n");

        ReportData data = new JtlParser().parse(file.toFile(), "run");

        assertEquals(samples + " samples, " + errors + " errors",
                data.getWholeRun().getSampleCount() + " samples, " + data.getWholeRun().getErrorCount() + " errors");
    }

    /** A redirected picture that JMeter's own thread downloads, while other threads' samplers are named like its hops. */
    @Test
    void whenTheFileWasSavedWithoutTheThreadCounts() throws IOException {
        counts = "";
        for (long at = 0; at < 3000; at += 1000) {
            thread = "Pages 1-1";
            passes(at, 40, "Page");
            passes(at, 10, "Page-0");
            passes(at + 10, 30, "Page-1");
            thread = "";
            passes(at + 10, 10, "Page-0");
            thread = "Steps 2-1";
            fails(at + 12, 5, "Page-1");
            thread = "Steps 2-2";
            fails(at + 13, 5, "Page-2");
            thread = "ResDownload-Thread-5";
            passes(at + 20, 20, "Page-1");
        }
        theFileCounts(9, 6);
    }
}
