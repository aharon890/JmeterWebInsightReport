package com.jmeterwebinsightreport.core.parser;

import com.jmeterwebinsightreport.core.model.ReportData;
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
        "transaction-of-0-ms, 8, 0",
        "transaction-of-0-ms-in-a-transaction, 4, 0",
        "transaction-of-0-ms-on-another-clock, 2, 0",
        "transactions-with-a-last-step-of-0-ms, 6, 6",
    })
    void theWholeRunIsWhatAListenerInThePlanReceived(String file, long samples, long errors)
            throws IOException, URISyntaxException {
        File jtl = new File(Objects.requireNonNull(getClass().getResource("/jtl/nesting-" + file + ".jtl")).toURI());

        ReportData data = new JtlParser().parse(jtl, file);

        assertEquals(samples, data.getWholeRun().getSampleCount(), "samples");
        assertEquals(errors, data.getWholeRun().getErrorCount(), "errors");
    }
}
