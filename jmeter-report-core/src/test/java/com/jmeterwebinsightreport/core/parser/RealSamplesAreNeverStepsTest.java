package com.jmeterwebinsightreport.core.parser;

import com.jmeterwebinsightreport.core.model.ReportData;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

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

    /** The transaction right inside a parent sample, as JMeter writes it: without a thread's name, and it counts 0 threads. */
    private void withoutAThread(long at, long elapsed, String label, int steps) {
        String named = thread;
        String counted = counts;
        thread = "";
        counts = ",0,0";
        transaction(at, elapsed, label, steps);
        thread = named;
        counts = counted;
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

    /**
     * Two to four transactions in each other, none with a parent sample, around a step and often a pause, which JMeter
     * counts among the N and gives no row. Where the step took 0 ms, the outer ones are read as steps of the inner one, a
     * known gap: 2 of the 6 loops. No sampler after them is, and no transaction of the loops with a step of 1 ms.
     */
    @ParameterizedTest(name = "{0} transactions, {1} pauses, step passes: {2}, beside one with a parent sample: {3}")
    @CsvSource({
        "2, 0, true, false", "3, 0, false, false", "4, 0, true, false", "3, 0, true, true",
        "2, 1, true, false", "3, 1, true, false", "4, 1, true, false", "4, 1, false, false",
        "2, 1, true, true", "3, 1, false, true", "4, 1, true, true",
        "2, 3, true, false", "3, 3, false, false", "4, 3, true, true",
    })
    void whenTransactionsWithoutAParentSampleLieAroundAStepOfNoTime(int levels, int pauses, boolean stepPasses,
                                                                    boolean besideOneWithAParentSample) throws IOException {
        for (int loop = 0; loop < 6; loop++) {
            long at = loop * 1000L;
            int step = loop % 3 == 0 ? 0 : 1;
            int span = step + (pauses == 0 ? 1 : 20 * pauses);
            if (besideOneWithAParentSample) {
                transaction(at, 50, "Buy", 1);
                passes(at, 50, "Pay");
            }
            row(at + 100, step, "Set token", "OK", stepPasses);
            for (int level = 1; level <= levels; level++) {
                transaction(at + 100, span, "Level " + level, 1 + pauses);
            }
            fails(at + 102 + span, 40, "Ship");
            fails(at + 142 + span, 40, "Receipt");
        }
        int samples = 6 * (3 + levels + (besideOneWithAParentSample ? 1 : 0));
        theFileCounts(samples - 2 * (levels - 1), stepPasses ? 12 : 18);
    }

    /** Level 1 is read as if it held Level 2 (the same gap), until Health, whose Ping certainly came before it. */
    @Test
    void whenATransactionRightAfterThemHadItsStepsBefore() throws IOException {
        for (long at = 0; at < 4000; at += 1000) {
            passes(at, 0, "Set token");
            transaction(at, 20, "Level 1", 4);
            transaction(at, 20, "Level 2", 4);
            passes(at + 20, 1, "Ping");
            transaction(at + 20, 1, "Health", 1);
            fails(at + 21, 40, "Ship");
            fails(at + 61, 40, "Receipt");
        }
        theFileCounts(28 - 4 * 2, 8);
    }

    /**
     * {@code jmeter.save.saveservice.subresults=false} again. Flow, without a parent sample around Buy, which generates one,
     * and Ship are read as Buy's steps, a known gap. Delivery, whose Ship came before it, shows that Buy is over.
     */
    @Test
    void whenTheFileWasSavedWithoutSubResultsAndATransactionLiesAroundOneWithAParentSample() throws IOException {
        for (long at = 0; at < 4000; at += 1000) {
            transaction(at, 50, "Buy", 5);
            transaction(at, 50, "Flow", 1);
            fails(at + 50, 40, "Ship");
            transaction(at + 50, 40, "Delivery", 1);
            fails(at + 90, 40, "Receipt");
            fails(at + 130, 40, "Bill");
        }
        theFileCounts(24 - 4 * 2, 12 - 4);
    }

    /**
     * Level 1 to 3 generate no parent sample and are read first, the last one's row without a thread's name. Order, around
     * them all, generates one: its row comes next, and it is a sample too, and no step of Level 1.
     */
    @ParameterizedTest(name = "{0} transactions in one with a parent sample, step of {1} ms, {2} pauses")
    @CsvSource({"2, 5, 0", "2, 5, 2", "2, 0, 0", "2, 0, 2", "3, 0, 0"})
    void whenAParentSampleLiesAroundTransactionsWithoutOne(int levels, int step, int pauses) throws IOException {
        for (long at = 0; at < 4000; at += 1000) {
            int span = step + 10 * pauses;
            for (int level = 1; level < levels; level++) {
                transaction(at, span, "Level " + level, 1 + pauses);
            }
            withoutAThread(at, span, "Level " + levels, 1 + pauses);
            transaction(at, span + 3, "Order", 1);
            passes(at, step, "Set token");
            fails(at + span + 3, 40, "Ship");
            fails(at + span + 43, 40, "Receipt");
        }
        theFileCounts(4 * (levels + 3), 8);
    }

    /** The same, when Level 1 began a millisecond after Level 2: it had its step for certain then, and Level 2 had it. */
    @Test
    void whenTheClockMovedBetweenTransactionsInAParentSample() throws IOException {
        for (long at = 0; at < 4000; at += 1000) {
            transaction(at + 1, 5, "Level 1", 1);
            transaction(at, 7, "Level 2", 1);
            withoutAThread(at, 8, "Level 3", 1);
            transaction(at, 30, "Order", 1);
            passes(at + 1, 5, "Set token");
            fails(at + 30, 40, "Ship");
        }
        theFileCounts(4 * 5, 4);
    }

    /** Order and Pay both generate a parent sample; between their rows is one that another thread's Level 1 left. */
    @Test
    void whenAnotherThreadsRowStandsBetweenTwoParentSamples() throws IOException {
        for (long at = 0; at < 4000; at += 1000) {
            transaction(at, 30, "Order", 1);
            withoutAThread(at, 30, "Level 1", 1);
            transaction(at, 30, "Pay", 1);
            passes(at, 30, "Send");
            fails(at + 30, 40, "Ship");
        }
        theFileCounts(4 * 3, 4);
    }

    /** Flow is around Login alone. The row between theirs is another thread's: too short for Login, or too long for Flow. */
    @ParameterizedTest(name = "a transaction of {1} ms, from {0} ms")
    @CsvSource({"10, 2", "0, 100"})
    void whenAnotherThreadsRowDoesNotFitBetweenTwoTransactions(long from, long took) throws IOException {
        for (long at = 0; at < 4000; at += 1000) {
            transaction(at, 40, "Buy", 2);
            passes(at, 20, "Cart");
            passes(at + 20, 20, "Pay");
            transaction(at + 40, 40, "Pack", 1);
            passes(at + 40, 40, "Label");
            passes(at + 100, 30, "Send");
            transaction(at + 100, 30, "Login", 1);
            withoutAThread(at + 100 + from, took, "Level 1", 1);
            transaction(at + 100, 31, "Flow", 1);
            passes(at + 131, 0, "Check");
            fails(at + 131, 40, "Ship");
        }
        theFileCounts(4 * 8, 4);
    }

    /** Flow is around Login alone, and no row between the two says more: the one without a thread was read before both. */
    @Test
    void whenARowWithoutAThreadWasReadBefore() throws IOException {
        for (long at = 0; at < 4000; at += 1000) {
            passes(at, 30, "Send");
            withoutAThread(at, 30, "Level 1", 1);
            transaction(at, 30, "Login", 1);
            transaction(at, 32, "Flow", 1);
            fails(at + 31, 40, "Ship");
            fails(at + 71, 40, "Receipt");
        }
        theFileCounts(4 * 6, 8);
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
