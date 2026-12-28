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
 * Results files JMeter 5.6.3 wrote with its defaults, most of real HTTP requests to a server on the same computer, cut to
 * the first loops of their threads. Each is held to what a Simple Data Writer without sub-results in the same test plan
 * received: the samples and errors JMeter's Aggregate Report in the plan counts, and the run's own report (F-248, F-861).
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
        // Two users load a page with a frame at once. One thread downloads a picture for each, and the first hop of the first
        // user's picture, whose row names no thread, comes after the other user's (F-872)
        "pictures-of-two-users-on-one-download-thread, 2, 0",
        // JMeter's Debug PostProcessor adds a part to its request, that mostly took no time: once and twice, after a request
        // that took none, and in transactions with and without a parent sample, whose next step fails now and then
        "debug-postprocessor, 84, 5",
        // The same while users start: the Debug PostProcessor counts the threads anew
        "parts-while-users-start, 80, 2",
        // Scripts: addSubResult, storeSubResult, a part that failed in a step that did not, one that took time and then one
        "parts-that-a-script-adds, 84, 0",
        "parts-beside-redirects-and-pictures, 50, 0",
        // No parts: the plan itself names a sampler "Order-0", right after its "Order"
        "samplers-named-like-a-part, 128, 0",
    })
    void theWholeRunIsWhatAListenerInThePlanReceived(String file, long samples, long errors)
            throws IOException, URISyntaxException {
        File jtl = new File(Objects.requireNonNull(getClass().getResource("/jtl/nesting-" + file + ".jtl")).toURI());

        ReportData data = new JtlParser().parse(jtl, file);

        assertEquals(samples, data.getWholeRun().getSampleCount(), "samples");
        assertEquals(errors, data.getWholeRun().getErrorCount(), "errors");
    }
}
