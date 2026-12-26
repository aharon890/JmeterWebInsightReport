package com.jmeterwebinsightreport.report.listener;

import com.jmeterwebinsightreport.core.model.ReportData;
import com.jmeterwebinsightreport.core.model.SamplerStatistics;
import com.jmeterwebinsightreport.core.parser.JtlParser;
import com.jmeterwebinsightreport.core.stats.LiveStatisticsEngine;
import com.jmeterwebinsightreport.core.util.RunIdentity;
import org.apache.jmeter.samplers.SampleEvent;
import org.apache.jmeter.samplers.SampleResult;
import org.apache.jmeter.samplers.SampleSaveConfiguration;
import org.apache.jmeter.save.CSVSaveService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.io.PrintWriter;
import java.lang.reflect.Field;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * One run, two reports, one count: the listener's, which receives a redirect's hops and a page's embedded resources
 * inside their request, and the one {@code -g} rebuilds from the results file, where JMeter writes them as rows of
 * their own right after it.
 *
 * <p>Each test hands the same samples to the listener and to JMeter's own results file writer
 * ({@link CSVSaveService#saveSampleResult}), reads that file back, and holds both reports to numbers counted by hand:
 * one sample for each result a listener in the test plan receives, as JMeter's Aggregate Report counts its TOTAL.
 */
class SubResultsBothPathsTest {

    private static final long T = 1_797_946_698_000L;

    @TempDir
    Path work;

    /** The run, in the order its samples ended. */
    private final List<SampleResult> run = new ArrayList<>();
    private WebInsightReportListener listener;
    private LiveStatisticsEngine engine;

    @BeforeEach
    void aListenerWithAnEngine() throws ReflectiveOperationException {
        listener = new WebInsightReportListener();
        engine = new LiveStatisticsEngine();
        Field f = WebInsightReportListener.class.getDeclaredField("statsEngine");
        f.setAccessible(true);
        f.set(listener, engine);
    }

    /** A sample that starts {@code at} ms into the run. */
    private static SampleResult sample(String label, String thread, long at, long took, String code) {
        SampleResult r = SampleResult.createTestSample(T + at, T + at + took);
        r.setSampleLabel(label);
        r.setThreadName(thread);
        r.setResponseCode(code);
        r.setResponseMessage("200".equals(code) ? "OK" : "answer " + code);
        r.setSuccessful(!code.startsWith("4") && !code.startsWith("5"));
        return r;
    }

    /** The two reports of the run, each held to the counts given; returns the rebuilt one. */
    private ReportData bothCount(long samples, long errors) throws IOException {
        File file = work.resolve("results.jtl").toFile();
        SampleSaveConfiguration columns = new SampleSaveConfiguration();
        try (PrintWriter out = new PrintWriter(file, "UTF-8")) {
            out.println(CSVSaveService.printableFieldNamesToString(columns));
            for (SampleResult r : run) {
                r.setSaveConfig(columns);
                SampleEvent event = new SampleEvent(r, "Users");
                CSVSaveService.saveSampleResult(event, out);
                listener.sampleOccurred(event);
            }
        }
        ReportData live = engine.buildReportData("run");
        JtlParser parser = new JtlParser();
        // sampleresult.timestamp.start as this JVM's SampleResult read it: the file is read the way JMeter wrote it
        parser.setTimestampIsStart(sample("probe", "Users 1-1", 0, 1, "200").getTimeStamp() == T);
        ReportData rebuilt = parser.parse(file, "run");
        assertEquals(samples, live.getWholeRun().getSampleCount(), "the listener's report: samples");
        assertEquals(errors, live.getWholeRun().getErrorCount(), "the listener's report: errors");
        assertEquals(samples, rebuilt.getWholeRun().getSampleCount(), "the rebuilt report: samples");
        assertEquals(errors, rebuilt.getWholeRun().getErrorCount(), "the rebuilt report: errors");
        assertEquals(RunIdentity.of(live), RunIdentity.of(rebuilt), "one run, one run id");
        assertEquals(rows(live), rows(rebuilt), "every row's samples, errors and place");
        return rebuilt;
    }

    private static Map<String, String> rows(ReportData data) {
        Map<String, String> rows = new TreeMap<>();
        for (SamplerStatistics s : data.getSamplerStatistics()) {
            rows.put(s.getSamplerName(), s.getSampleCount() + " samples, " + s.getErrorCount() + " errors, under "
                    + s.getParentSamplerName() + ", also inside " + s.getAlsoRunsInside()
                    + (s.isTransactionController() ? ", a transaction" : ""));
        }
        return rows;
    }

    /** A request that followed a redirect: its own time is its two hops'. */
    private static SampleResult redirected(String label, String thread, long at) {
        SampleResult r = sample(label, thread, at, 17, "200");
        r.addSubResult(sample(label, thread, at, 17, "302"));
        r.addSubResult(sample(label, thread, at + 17, 18, "200"));
        return r;
    }

    /** A page and its resources; {@code last} is the last one's code. JMeter fails the page with its resource. */
    private static SampleResult page(String label, String thread, long at, String last) {
        SampleResult r = sample(label, thread, at, 22, "200");
        r.addSubResult(sample(label, thread, at, 22, "200"));
        r.addSubResult(sample(label, thread, at + 22, 2, "204"));
        r.addSubResult(sample(label, thread, at + 24, 0, last));
        r.setSuccessful(!last.startsWith("4"));
        return r;
    }

    @Test
    void redirectsAndEmbeddedResourcesCountOnceInBothReports() throws IOException {
        run.add(redirected("Old link", "Users 1-1", 0));
        run.add(page("Product", "Users 1-2", 5, "200"));
        run.add(sample("Home", "Users 1-1", 40, 10, "200"));
        run.add(page("Product", "Users 1-1", 60, "404"));
        run.add(redirected("Old link", "Users 1-2", 70));

        ReportData rebuilt = bothCount(5, 1);

        assertEquals("2 samples, 0 errors, under Old link, also inside []", rows(rebuilt).get("Old link-0"));
        assertEquals("2 samples, 1 errors, under Product, also inside []", rows(rebuilt).get("Product-2"));
    }

    @Test
    void insideATransactionAndOutsideOneTheyAreReadAlike() throws IOException {
        SampleResult checkout = sample("Checkout", "Users 1-1", 0, 60, "200");
        checkout.setResponseMessage("Number of samples in transaction : 2, number of failing samples : 0");
        checkout.addSubResult(redirected("Old link", "Users 1-1", 0), false);
        checkout.addSubResult(sample("Pay", "Users 1-1", 40, 20, "200"), false);
        run.add(checkout);
        run.add(redirected("Old link", "Users 1-1", 70));
        run.add(sample("Home", "Users 1-1", 120, 10, "200"));

        bothCount(3, 0);
    }

    /** JMeter names a resource's own hops before the page takes it, so they keep the page's name and start at 0 again. */
    @Test
    void anEmbeddedResourceThatWasRedirectedKeepsItsHops() throws IOException {
        SampleResult r = sample("Page", "Users 1-1", 0, 20, "200");
        r.addSubResult(sample("Page", "Users 1-1", 0, 20, "200"));
        r.addSubResult(redirected("Page", "Users 1-1", 20));
        r.addSubResult(sample("Page", "Users 1-1", 60, 5, "200"));
        run.add(r);
        run.add(sample("Home", "Users 1-1", 70, 10, "200"));

        bothCount(2, 0);
    }

    /** {@code prev.setSampleLabel(...)} in a post-processor renames the request and leaves its sub-results' names. */
    @Test
    void aRequestRenamedAfterItRanKeepsItsSubResults() throws IOException {
        SampleResult r = redirected("Old link", "Users 1-1", 0);
        r.setSampleLabel("Old link, order 7");
        run.add(r);
        run.add(sample("Home", "Users 1-1", 40, 10, "200"));

        bothCount(2, 0);
    }

    /** Samplers a test plan itself names like sub-results ran on their own: each is a sample of the run. */
    @Test
    void samplersNamedLikeSubResultsAreCounted() throws IOException {
        run.add(sample("Step", "Users 1-1", 0, 10, "200"));
        run.add(sample("Step-0", "Users 1-1", 10, 10, "200"));
        run.add(sample("Step-1", "Users 1-1", 20, 10, "500"));
        // so fast that all three share one millisecond
        run.add(sample("Fast", "Users 1-1", 40, 0, "200"));
        run.add(sample("Fast-1", "Users 1-1", 40, 0, "200"));
        run.add(sample("Fast-2", "Users 1-1", 40, 0, "200"));
        // a request with real sub-results, and samplers that go on counting
        run.add(redirected("Step", "Users 1-1", 50));
        run.add(sample("Step-2", "Users 1-1", 85, 10, "200"));

        bothCount(8, 1);
    }

    /** A transaction that generates no parent sample is a sample of its own, whatever number its name ends in. */
    @Test
    void aTransactionNamedLikeASubResultIsCounted() throws IOException {
        for (int loop = 0; loop < 3; loop++) {
            run.add(sample("Pay", "Users 1-1", loop * 100, 60, "500"));
            SampleResult checkout = sample("Checkout-" + loop, "Users 1-1", loop * 100, 60, "500");
            checkout.setResponseMessage("Number of samples in transaction : 1, number of failing samples : 1");
            run.add(checkout);
        }
        bothCount(6, 6);
    }

    /** JMeter's default, no parent sample: a transaction around one request, and one around that. */
    @Test
    void transactionsAroundOneRequestAreAllCounted() throws IOException {
        for (int loop = 0; loop < 2; loop++) {
            run.add(sample("Login", "Users 1-1", loop * 100, 60, "200"));
            for (String name : new String[] {"Login", "Flow"}) {
                SampleResult around = sample(name, "Users 1-1", loop * 100, 60, "200");
                around.setResponseMessage("Number of samples in transaction : 1, number of failing samples : 0");
                run.add(around);
            }
        }
        bothCount(6, 0);
    }

    /** "Item" at 5 ms, then a sampler of the plan named "Item-0" that took no time. */
    @Test
    void aFastSamplerNamedLikeAFirstSubResultIsCounted() throws IOException {
        run.add(sample("Item", "Users 1-1", 0, 5, "200"));
        run.add(sample("Item-0", "Users 1-1", 5, 0, "200"));

        bothCount(2, 0);
    }

    @Test
    void inATransactionTheyTakeTheirPlaceAmongItsRequests() throws IOException {
        SampleResult flow = sample("Flow", "Users 1-1", 0, 30, "200");
        flow.setResponseMessage("Number of samples in transaction : 3, number of failing samples : 0");
        flow.addSubResult(sample("Step", "Users 1-1", 0, 10, "200"), false);
        flow.addSubResult(sample("Step-0", "Users 1-1", 10, 10, "200"), false);
        flow.addSubResult(sample("Step-1", "Users 1-1", 20, 10, "200"), false);
        run.add(flow);
        run.add(sample("Home", "Users 1-1", 40, 10, "200"));

        bothCount(2, 0);
    }
}
