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
 * Transactions in results files JMeter 5.6.3 wrote, cut to a few loops of their threads. Each is held to the samples and
 * errors a listener in the test plan received: a transaction with a parent sample is one, and one without is a sample
 * beside its steps (F-844, F-277, F-845).
 */
class TransactionsOfRealRunsTest {

    @ParameterizedTest(name = "{0}: {1} samples, {2} errors")
    @CsvSource({
        // Transactions inside each other, none with a parent sample, around steps that took no time (F-844)
        "three-levels, 60, 12",
        "steps-of-0-ms, 20, 5",
        // The same, each with a parent sample
        "one-in-another, 72, 24",
        // Without parent samples inside one with it
        "none-in-a-parent, 64, 13",
        "one-parent-around-others, 40, 7",
        // Saved without sub-results: the steps of the transactions with a parent sample are not in the file (F-277)
        "steps-not-saved, 30, 2",
        // The same with failed steps: a transaction with a parent sample has their code, and one around it has none
        "steps-not-saved-and-failed, 36, 28",
        // Saved without the IdleTime column (F-845)
        "no-idle-time, 30, 2",
        "no-idle-time-with-a-parent, 9, 0",
        // The same with "Visit" around "Prepare", both with a parent sample, "Visit" with its timers included and a pause at
        // its end: its time is longer than its steps', and nothing in the file says why. JSR223 Samplers, and HTTP requests
        "timers-included-no-idle-time, 16, 0",
        "timers-included-no-idle-time-http, 16, 0",
        // The same with one name for two of them: "Visit" without a parent sample around "Visit" with one, around "Buy"
        "one-name-for-two-kinds-no-idle-time, 32, 0",
        // Saved with neither the IdleTime column nor sub-results, every step took 0 ms: "Home", then "Visit" and "Order", each
        // with a parent sample. Nothing but the names says that the next rows are no steps of theirs
        "steps-of-0-ms-not-saved, 24, 0",
        // Saved without the column but with sub-results: "Checkout" with a parent sample around "Voucher" without one, which
        // runs every second time, and a script. Only the row of "Home" has bytes
        "steps-in-an-inner-transaction-no-idle-time, 20, 0",
        // A Response Assertion on a transaction, for its "sub-samples only", fails its steps after JMeter counted them
        "steps-failed-by-an-assertion, 16, 8",
        // The same with a Java Request without a response code: a failed step without a code, in a transaction with one
        "steps-without-a-code-failed-by-an-assertion, 20, 10",
        // "Order 2-31": no other row says what the last one of each thread is, whose thread ended before two more rows
        "names-used-once, 32, 0",
        // Its rows sorted by their time stamps afterwards: a transaction's row then stands before its steps in any case
        "sorted-by-time, 100, 26",
        // Users stopped in the middle of a transaction around another one, that had finished as its first, a middle or its
        // last step: a transaction that was cut off is no step of the one inside it. Two and three of them, all with a
        // parent sample: the thread groups' duration was over, Shutdown, StopTestNow, and "Stop Thread" after an error
        "ended-by-time, 21, 0",
        "ended-by-shutdown, 21, 2",
        "ended-by-stoptestnow, 21, 3",
        "ended-by-stop-thread, 21, 6",
        // Three and four transactions, each the first or the only thing in the one around it, whose users were stopped in the
        // pause after them. No whole visit shows which of two is the outer one, and the last one says it of itself alone
        "each-the-first-in-the-next, 15, 0",
        "each-the-first-in-the-next-without-codes, 15, 0",
        // Users stopped inside transactions with a parent sample whose last step, a script, took 0 ms: it begins when the
        // transaction ends (F-860). Three of them inside each other after StopTestNow, and one after Shutdown whose script failed
        "ended-in-a-step-of-0-ms, 15, 3",
        "ended-in-a-failed-step-of-0-ms, 8, 4",
        // Stopped in the pause before the first step of "Pay" in "Order" in "Visit": "Order" has a huge negative time
        "ended-before-its-first-step, 9, 0",
        // "Browse" twice in a "Visit" that a failed step stopped, the first time with nothing to run: "0 samples in transaction"
        "ended-beside-one-in-which-nothing-ran, 6, 2",
    })
    void theWholeRunIsWhatAListenerInThePlanReceived(String file, long samples, long errors)
            throws IOException, URISyntaxException {
        File jtl = new File(Objects.requireNonNull(getClass().getResource("/jtl/transactions-" + file + ".jtl")).toURI());

        ReportData data = new JtlParser().parse(jtl, file);

        assertEquals(samples, data.getWholeRun().getSampleCount(), "samples");
        assertEquals(errors, data.getWholeRun().getErrorCount(), "errors");
    }
}
