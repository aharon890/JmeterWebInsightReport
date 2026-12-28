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
import java.io.StringWriter;
import java.lang.reflect.Field;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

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
    /** The file's rows of each sample and the next one in turn, as two threads that end together write them. */
    private boolean twoWriteAtOnce;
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
            List<String> before = List.of();
            for (SampleResult r : run) {
                r.setSaveConfig(columns);
                SampleEvent event = new SampleEvent(r, "Users");
                StringWriter text = new StringWriter();
                CSVSaveService.saveSampleResult(event, new PrintWriter(text));
                List<String> rows = text.toString().lines().collect(Collectors.toList());
                if (twoWriteAtOnce && before.isEmpty() && r != run.get(run.size() - 1)) {
                    before = rows;
                } else {
                    for (int i = 0; i < Math.max(before.size(), rows.size()); i++) {
                        for (List<String> one : List.of(before, rows)) {
                            if (i < one.size()) {
                                out.println(one.get(i));
                            }
                        }
                    }
                    before = List.of();
                }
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

    /**
     * A group as JMeter's HTTP sampler makes it of a response and what followed it: a redirect
     * ({@code HTTPSamplerBase.followRedirects}) or a page ({@code downloadPageResources}). Nothing has a thread's name
     * yet, so the first keeps none, and the rest take the name of the thread that does the work, {@code worker}.
     */
    private static SampleResult group(String worker, SampleResult first, SampleResult... rest) {
        String thisThread = Thread.currentThread().getName();
        Thread.currentThread().setName(worker);
        try {
            SampleResult all = new SampleResult(first);
            all.addRawSubResult(first);
            for (SampleResult next : rest) {
                all.addSubResult(next);
            }
            return all;
        } finally {
            Thread.currentThread().setName(thisThread);
        }
    }

    /** What JMeter's thread does with a request's result ({@code JMeterThread.fillThreadInformation}). */
    private static SampleResult asRequestOf(String thread, SampleResult r) {
        List<SampleResult> filled = new ArrayList<>(List.of(r));
        filled.addAll(List.of(r.getSubResults()));
        for (SampleResult one : filled) {
            one.setThreadName(thread);
            one.setGroupThreads(2);
            one.setAllThreads(2);
        }
        return r;
    }

    /** A page with a redirected picture between two others; {@code worker} downloads the redirected one. */
    private static SampleResult pageWithARedirectedPicture(String thread, String worker, long at, long hop) {
        return asRequestOf(thread, group(thread, sample("Page", "", at, 10, "200"),
                sample("Page", "", at + 10, 2, "200"),
                group(worker, sample("Page", "", at + 12, hop, "302"), sample("Page", "", at + 12 + hop, 1, "302"),
                        sample("Page", "", at + 13 + hop, 1, "200")),
                sample("Page", "", at + 14 + hop, 1, "200")));
    }

    /** A page with a frame that has two pictures of its own, the second redirected. */
    private static SampleResult pageWithAFrame(String thread, String frameWorker, String pictureWorker, long at) {
        return asRequestOf(thread, group(thread, sample("Framed", "", at, 10, "200"),
                group(frameWorker, sample("Framed", "", at + 10, 4, "200"), sample("Framed", "", at + 14, 2, "200"),
                        group(pictureWorker, sample("Framed", "", at + 16, 0, "302"), sample("Framed", "", at + 16, 2, "200")),
                        sample("Framed", "", at + 18, 1, "200")),
                sample("Framed", "", at + 19, 3, "200")));
    }

    private static SampleResult transaction(String label, String thread, long at, long took, long idle, SampleResult... steps) {
        SampleResult t = sample(label, thread, at, took + idle, "200");
        t.setIdleTime(idle);
        t.setEndTime(T + at + took + idle);
        t.setResponseMessage("Number of samples in transaction : " + steps.length + ", number of failing samples : 0");
        for (SampleResult step : steps) {
            t.addSubResult(step, false);
        }
        return t;
    }

    /** JMeter writes such a group's first row without a thread, which a results file of any page test holds (F-248). */
    @Test
    void aRedirectedPicturesHopsAreThePagesThoughTheFirstNamesNoThread() throws IOException {
        twoWriteAtOnce = true;
        run.add(pageWithARedirectedPicture("Users 1-1", "Users 1-1", 0, 3));
        run.add(pageWithARedirectedPicture("Users 1-2", "Users 1-2", 0, 3));
        run.add(sample("Fails", "Users 1-1", 30, 5, "500"));
        run.add(pageWithARedirectedPicture("Users 1-2", "Users 1-2", 30, 0));

        ReportData rebuilt = bothCount(4, 1);

        assertEquals("6 samples, 0 errors, under Page, also inside [Page-2]", rows(rebuilt).get("Page-0"));
    }

    /** Parallel downloads: the rest of the group names the thread that downloaded it, never the user's. */
    @Test
    void aRedirectedPictureDownloadedInParallelIsThePages() throws IOException {
        twoWriteAtOnce = true;
        run.add(pageWithARedirectedPicture("Users 1-1", "ResDownload-Thread-5", 0, 3));
        run.add(pageWithARedirectedPicture("Users 1-2", "ResDownload-Thread-4", 1, 2));
        // the pool's threads work for any user, and for the next page
        run.add(pageWithARedirectedPicture("Users 1-1", "ResDownload-Thread-4", 30, 2));
        run.add(pageWithARedirectedPicture("Users 1-2", "ResDownload-Thread-4", 40, 2));
        run.add(sample("Page-1", "Users 1-1", 50, 10, "200"));

        bothCount(5, 0);
    }

    @Test
    void aFramesPicturesAreThePages() throws IOException {
        twoWriteAtOnce = true;
        run.add(pageWithAFrame("Users 1-1", "Users 1-1", "Users 1-1", 0));
        run.add(pageWithAFrame("Users 1-2", "Users 1-2", "Users 1-2", 0));
        run.add(pageWithAFrame("Users 1-1", "ResDownload-Thread-1", "ResDownload-Thread-2", 40));
        run.add(pageWithAFrame("Users 1-2", "ResDownload-Thread-3", "ResDownload-Thread-1", 40));
        run.add(sample("Home", "Users 1-1", 70, 10, "200"));

        bothCount(5, 0);
    }

    @Test
    void groupsInsideATransactionTakeNoPlaceAmongItsRequests() throws IOException {
        twoWriteAtOnce = true;
        for (int user = 1; user <= 2; user++) {
            String thread = "Users 1-" + user;
            run.add(transaction("Buy", thread, 0, 60, 0, pageWithARedirectedPicture(thread, thread, 0, 3),
                    pageWithAFrame(thread, "ResDownload-Thread-" + user, "ResDownload-Thread-3", 20), sample("Next", thread, 45, 15, "200")));
        }
        run.add(sample("Home", "Users 1-1", 60, 10, "200"));

        bothCount(3, 0);
    }

    /** Only a sampler's own scripts and debug samplers: the transaction, its step and the next request share a time. */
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

    /** A script gave its request a part and no thread's name: JMeter counts no threads into that one either (F-872). */
    @Test
    void aPartWithoutAThreadIsNeverCounted() throws IOException {
        SampleResult login = sample("Login", "Users 1-1", 0, 20, "200");
        login.addRawSubResult(sample("measured by a script", "", 5, 10, "200"));
        run.add(login);
        run.add(sample("Home", "Users 1-1", 30, 10, "200"));

        bothCount(2, 0);
    }

    /** "Item" at 5 ms, then a sampler of the plan named "Item-0" that took no time, but for the second visit's. */
    @Test
    void aFastSamplerNamedLikeAFirstSubResultIsCounted() throws IOException {
        run.add(sample("Item", "Users 1-1", 0, 5, "200"));
        run.add(sample("Item-0", "Users 1-1", 5, 0, "200"));
        run.add(sample("Item", "Users 1-1", 10, 5, "200"));
        run.add(sample("Item-0", "Users 1-1", 15, 3, "200"));

        bothCount(4, 0);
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

    /** A transaction that generates a parent sample, as JMeter writes it when it ended, or when the end of the test cut it off. */
    private static SampleResult parentSample(String label, long at, long end, String message, SampleResult... steps) {
        SampleResult transaction = SampleResult.createTestSample(T + at, end < 0 ? 0 : T + end);
        transaction.setSampleLabel(label);
        transaction.setThreadName("Users 1-1");
        transaction.setResponseCode(steps.length == 0 ? "" : "200");
        transaction.setResponseMessage(message);
        transaction.setSuccessful(true);
        for (SampleResult step : steps) {
            transaction.addSubResult(step, false);
        }
        return transaction;
    }

    /** The user was in "Order" in "Buy". Its script took no time, and "Order" was in the pause before its first step (F-860). */
    @Test
    void theStepsOfATransactionThatTheEndOfTheTestCutOffCountWithIt() throws IOException {
        String finished = "Number of samples in transaction : %d, number of failing samples : 0";
        run.add(parentSample("Buy", 0, 60, String.format(finished, 3),
                sample("Cart", "Users 1-1", 0, 30, "200"),
                sample("Set token", "Users 1-1", 30, 0, "200"),
                parentSample("Order", 30, 60, String.format(finished, 1), sample("Pay", "Users 1-1", 30, 30, "200"))));
        run.add(parentSample("Buy", 100, 130, "",
                sample("Cart", "Users 1-1", 100, 30, "200"),
                sample("Set token", "Users 1-1", 130, 0, "200"),
                parentSample("Order", 130, -1, "")));

        ReportData rebuilt = bothCount(2, 0);

        assertEquals(engine.buildReportData("run").getMetadata().getSamplesWithNoEnd(), rebuilt.getMetadata().getSamplesWithNoEnd(),
                "the transactions with a huge negative time");
        assertEquals(Map.of("Order", 1L), rebuilt.getMetadata().getSamplesWithNoEnd());
        assertFalse(engine.buildReportData("run").getMetadata().isWholeRunHasOneWithNoEnd(), "it is a step of Buy");
        assertFalse(rebuilt.getMetadata().isWholeRunHasOneWithNoEnd(), "in the rebuilt report too: the whole run's average is right");
    }
}
