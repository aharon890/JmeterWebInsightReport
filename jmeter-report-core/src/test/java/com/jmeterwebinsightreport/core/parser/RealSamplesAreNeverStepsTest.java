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
 * Results files whose samples start where a transaction ended, or are named like a sub-result, and are the plan's own.
 * One taken for a step or a sub-result is lost to every total, and a failed one turns a FAIL into a PASS: a file that
 * leaves a doubt may count a row too many, and never one too few.
 */
class RealSamplesAreNeverStepsTest {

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

    private void transaction(long at, long elapsed, String label, int steps) {
        row(at, elapsed, label, "Number of samples in transaction : " + steps + ", number of failing samples : 0", true);
    }

    private void theFileCounts(long samples, long errors) throws IOException {
        String header = "timeStamp,elapsed,label,responseCode,responseMessage,threadName,dataType,success,failureMessage,"
                + "bytes,sentBytes" + (counts.isEmpty() ? "" : THREADS) + ",URL,Latency,IdleTime,Connect\n";
        Path file = Files.writeString(dir.resolve("results.jtl"), header + String.join("\n", rows) + "\n");

        ReportData data = new JtlParser().parse(file.toFile(), "run");

        assertEquals(samples + " samples, " + errors + " errors",
                data.getWholeRun().getSampleCount() + " samples, " + data.getWholeRun().getErrorCount() + " errors");
    }

    /** {@code jmeter.save.saveservice.subresults=false}: Buy generates a parent sample, and its three steps are not here. */
    @Test
    void whenTheFileWasSavedWithoutSubResults() throws IOException {
        for (long at = 0; at < 3000; at += 1000) {
            transaction(at, 60, "Buy", 3);
            passes(at + 60, 0, "Prepare data");
            fails(at + 60, 40, "Ship");
            fails(at + 100, 40, "Receipt");
        }
        theFileCounts(12, 6);
    }

    @Test
    void whenTheFileWasSavedWithoutSubResultsAndEveryTransactionTookNoTime() throws IOException {
        for (long at = 0; at < 3000; at += 1000) {
            transaction(at, 0, "Prepare", 3);
            passes(at, 0, "Count");
            fails(at + 1, 40, "Ship");
            fails(at + 41, 40, "Receipt");
        }
        theFileCounts(12, 6);
    }

    /** Three steps, Prepare around them without a parent sample, and Check: all in one millisecond, after Buy. */
    @Test
    void whenATransactionWithoutAParentSampleTookNoTime() throws IOException {
        for (long at = 0; at < 3000; at += 1000) {
            transaction(at, 50, "Buy", 2);
            passes(at, 20, "Cart");
            passes(at + 20, 30, "Pay");
            passes(at + 50, 0, "Step 1");
            passes(at + 50, 0, "Step 2");
            passes(at + 50, 0, "Step 3");
            transaction(at + 50, 0, "Prepare", 3);
            passes(at + 50, 0, "Check");
            fails(at + 120, 60, "Ship");
            fails(at + 220, 60, "Receipt");
        }
        theFileCounts(24, 6);
    }

    /** Order generates no parent sample. Its first step took 0 ms, so its rows alone never say so for certain. */
    @Test
    void whenAnotherTransactionOfTheFileHasAParentSample() throws IOException {
        for (long at = 0; at < 4000; at += 1000) {
            passes(at, 0, "Token");
            transaction(at, 6, "Order", 1);
            passes(at + 6, 0, "Check");
            transaction(at + 10, 40, "Buy", 1);
            passes(at + 10, 40, "Pay");
            passes(at + 60, 0, "Token");
            transaction(at + 60, 1, "Order", 1);
            fails(at + 61, 0, "Check");
        }
        theFileCounts(28, 4);
    }

    /** Flow, without a parent sample around Login, began a millisecond later than Login by another reading of the clock. */
    @Test
    void whenTheClockMovedAMillisecondBetweenTwoTransactions() throws IOException {
        transaction(0, 18, "Login", 1);
        passes(0, 18, "Send");
        transaction(1, 18, "Flow", 1);
        fails(18, 9, "Pay");
        theFileCounts(3, 1);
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
