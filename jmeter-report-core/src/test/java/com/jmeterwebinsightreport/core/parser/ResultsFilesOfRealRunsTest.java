package com.jmeterwebinsightreport.core.parser;

import com.jmeterwebinsightreport.core.model.ReportData;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.File;
import java.io.IOException;
import java.net.URISyntaxException;
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Results files JMeter 5.6.3 wrote with its defaults, real HTTP requests to a server on the same computer, cut to the
 * first loops of their threads. Each is held to what a Simple Data Writer without sub-results in the same test plan
 * received: the samples and errors JMeter's Aggregate Report in the plan counts, and the run's own report (F-248).
 */
class ResultsFilesOfRealRunsTest {

    @ParameterizedTest(name = "{0}: {1} samples, {2} errors")
    @CsvSource({
        "picture-redirected, 2, 0",
        "picture-redirected-parallel-downloads, 2, 0",
        "frame-with-pictures, 2, 0",
        "picture-redirected-in-a-transaction, 2, 0",
        "frame-in-a-transaction, 2, 0",
        "picture-redirected-beside-a-failure, 8, 2",
        "saved-without-sub-results, 12, 6",
        "transaction-of-0-ms-beside-longer-ones, 20, 4",
        "transaction-of-0-ms-in-a-transaction, 4, 0",
        "transaction-of-0-ms-on-another-clock, 2, 0",
        "transactions-with-a-last-step-of-0-ms, 6, 6",
    })
    void theWholeRunIsWhatAListenerInThePlanReceived(String file, long samples, long errors)
            throws IOException, URISyntaxException {
        reads(file, samples, errors);
    }

    /**
     * A known gap: every transaction of this run took 0 ms, so nothing in its file says whether the row after one is its
     * step or the plan's next sampler. The 4 steps count beside the 8 samples a listener in the plan received: a row
     * too many, never a sample lost.
     */
    @Test
    void aFileThatDoesNotSayWhoseTheStepsAreKeepsThemAsSamples() throws IOException, URISyntaxException {
        reads("transaction-of-0-ms", 12, 0);
    }

    /**
     * A known gap: three transactions in each other, none with a parent sample, around a script step and a pause. Where
     * the step took 0 ms, the file reads as if the inner transaction held the outer ones and the sampler right after:
     * once in these six loops, 3 of the 30 samples and 1 of the 6 errors. The loops after it are read right.
     */
    @Test
    void transactionsWithoutAParentSampleAroundAStepOf0MsCostTheirOwnLoopOnly() throws IOException, URISyntaxException {
        reads("three-transactions-without-a-parent-sample", 27, 5);
    }

    /**
     * A parent sample around three transactions without one, around a Debug step of 0 or 1 ms. The second reads as a step
     * of the first in one of the three loops, a known gap: 1 of the 18 samples. The parent sample is counted in all.
     */
    @Test
    void aParentSampleAroundTransactionsWithoutOneIsNoStepOfTheirs() throws IOException, URISyntaxException {
        reads("parent-sample-around-three-transactions", 17, 3);
    }

    private void reads(String file, long samples, long errors) throws IOException, URISyntaxException {
        File jtl = new File(Objects.requireNonNull(getClass().getResource("/jtl/nesting-" + file + ".jtl")).toURI());

        ReportData data = new JtlParser().parse(jtl, file);

        assertEquals(samples, data.getWholeRun().getSampleCount(), "samples");
        assertEquals(errors, data.getWholeRun().getErrorCount(), "errors");
    }
}
