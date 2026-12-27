package com.jmeterwebinsightreport.report.listener;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jmeterwebinsightreport.core.model.ReportData;
import com.jmeterwebinsightreport.core.model.TimeSeriesBucket;
import com.jmeterwebinsightreport.report.exporter.ReportRebuild;
import com.jmeterwebinsightreport.report.generator.NonZeroExit;
import com.jmeterwebinsightreport.report.generator.ReportConfiguration;
import org.apache.jmeter.JMeter;
import org.apache.jmeter.engine.TreeCloner;
import org.apache.jmeter.engine.TurnElementsOn;
import org.apache.jmeter.reporters.ResultCollector;
import org.apache.jmeter.samplers.SampleEvent;
import org.apache.jmeter.samplers.SampleResult;
import org.apache.jmeter.testelement.TestPlan;
import org.apache.jmeter.util.JMeterUtils;
import org.apache.jorphan.collections.HashTree;
import org.apache.jorphan.collections.ListedHashTree;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * One run on several engines is one report over all of them.
 *
 * <p>JMeter's controller gives every remote engine a copy of the test plan ({@code ClientJMeterEngine.configure},
 * {@code new TreeCloner(false)}), and that cloner copies a {@code NoThreadClone} listener too: each engine's events
 * reach a listener of their own. These tests copy the plan the way the controller does, with JMeter's own classes,
 * and then call the copies as its RMI threads do: every copy is made before the first engine starts
 * ({@code DistributedRunner.init}, then {@code start}), and an engine's copy is turned on just before it starts.
 */
class DistributedRunTest {

    @TempDir
    Path work;

    private String failOnErrorBefore;
    private PrintStream outBefore;
    private final ByteArrayOutputStream console = new ByteArrayOutputStream();
    private int inFlightBefore;

    @BeforeAll
    static void initJMeterProperties() throws IOException {
        if (JMeterUtils.getJMeterProperties() == null) {
            File empty = File.createTempFile("wir-test-", ".properties");
            empty.deleteOnExit();
            JMeterUtils.loadJMeterProperties(empty.getAbsolutePath());
        }
    }

    /** A report this test cannot complete must not arrange a {@code halt(1)} on the test JVM. */
    @BeforeEach
    void quietly() {
        failOnErrorBefore = JMeterUtils.getProperty(NonZeroExit.FAIL_ON_ERROR);
        JMeterUtils.setProperty(NonZeroExit.FAIL_ON_ERROR, "false");
        inFlightBefore = WebInsightReportListener.runsInFlight();
        outBefore = System.out;
        System.setOut(new PrintStream(console, true, StandardCharsets.UTF_8));
    }

    @AfterEach
    void putBack() {
        System.setOut(outBefore);
        limitToStart(30_000);
        if (failOnErrorBefore == null) {
            JMeterUtils.getJMeterProperties().remove(NonZeroExit.FAIL_ON_ERROR);
        } else {
            JMeterUtils.setProperty(NonZeroExit.FAIL_ON_ERROR, failOnErrorBefore);
        }
    }

    /** How long an engine has to start, for this test. By name, so these tests can run on a build without it. */
    private void limitToStart(long millis) {
        try {
            java.lang.reflect.Field limit = WebInsightReportListener.class.getDeclaredField("millisToStart");
            limit.setAccessible(true);
            limit.setLong(null, millis);
        } catch (NoSuchFieldException e) {
            // a build that waits for ever
        } catch (IllegalAccessException e) {
            throw new AssertionError(e);
        }
    }

    // ---- a controller ----

    private static HashTree planOf(WebInsightReportListener... listeners) {
        HashTree tree = new ListedHashTree();
        HashTree inside = tree.add(new TestPlan("plan"));
        for (WebInsightReportListener listener : listeners) {
            inside.add(listener);
        }
        return tree;
    }

    /** One engine as the controller holds it: its copy of the plan, and the events of its listeners. */
    private static final class Engine {
        final String host;
        final HashTree plan;
        final List<WebInsightReportListener> listeners = new ArrayList<>();
        /** What a script of the plan names its threads, or null. */
        String rename;

        /** {@code ClientJMeterEngine.configure} */
        Engine(String host, HashTree tree) {
            this.host = host;
            TreeCloner copier = new TreeCloner(false);
            tree.traverse(copier);
            plan = copier.getClonedTree();
            for (Object inside : plan.getTree(plan.getArray()[0]).getArray()) {
                listeners.add((WebInsightReportListener) inside);
            }
        }

        /** {@code ClientJMeterEngine.runTest}, up to the call that starts the engine. */
        Engine turnedOn() {
            plan.traverse(new TurnElementsOn());
            return this;
        }

        /** The engine tells its copy that the test started. */
        Engine starts() {
            listeners.forEach(l -> l.testStarted(host));
            return this;
        }

        Engine samples(int count, boolean ok) {
            for (int i = 0; i < count; i++) {
                SampleResult result = new SampleResult();
                result.setSampleLabel("GET /" + host);
                result.setThreadName(host + "-Users 1-1");
                result.setStampAndTime(1_700_000_000_000L + i * 1000L, 120);
                result.setSuccessful(ok);
                result.setResponseCode(ok ? "200" : "500");
                listeners.forEach(l -> l.sampleOccurred(new SampleEvent(result, "Users")));
            }
            return this;
        }

        /** The rows of a results file that this engine's threads wrote, as the samples its copy received. */
        void receives(List<String> rows) {
            for (String row : rows) {
                String[] cells = row.split(",", -1);
                if (cells[5].startsWith(host + "-")) {
                    SampleResult result = SampleResult.createTestSample(Long.parseLong(cells[0]),
                            Long.parseLong(cells[0]) + Long.parseLong(cells[1]));
                    result.setSampleLabel(cells[2]);
                    result.setResponseCode(cells[3]);
                    result.setThreadName(rename != null ? rename : cells[5]);
                    result.setSuccessful(Boolean.parseBoolean(cells[7]));
                    result.setGroupThreads(Integer.parseInt(cells[11]));
                    result.setAllThreads(Integer.parseInt(cells[12]));
                    listeners.forEach(l -> l.sampleOccurred(new SampleEvent(result, "Users")));
                }
            }
        }

        void ends() {
            listeners.forEach(l -> l.testEnded(host));
        }
    }

    private WebInsightReportListener listener(String reportFilename) {
        WebInsightReportListener listener = new WebInsightReportListener();
        listener.setProperty(WebInsightReportListener.REPORT_OUTPUT_DIR, work.toString());
        listener.setProperty(WebInsightReportListener.REPORT_FILENAME, reportFilename);
        return listener;
    }

    private JsonNode summary(String name) throws IOException {
        return new ObjectMapper().readTree(work.resolve(name).toFile());
    }

    /** The reports announced on the console. */
    private int reports() {
        return console.toString(StandardCharsets.UTF_8).split("WEB-INSIGHT-REPORT: OK", -1).length - 1;
    }

    private void assertSamples(String json, long samples, long errors) throws IOException {
        JsonNode read = summary(json);
        assertEquals(samples, read.get("totalSamples").asLong(), "samples in " + json);
        assertEquals(errors, read.get("totalErrors").asLong(), "errors in " + json);
    }

    // ---- the runs ----

    @Test
    void twoEnginesMakeOneReportOfBoth() throws IOException {
        HashTree plan = planOf(listener("report.html"));
        Engine a = new Engine("10.0.0.1:1099", plan);
        Engine b = new Engine("10.0.0.2:1099", plan);
        a.turnedOn().starts();
        b.turnedOn().starts();
        assertEquals(inFlightBefore + 1, WebInsightReportListener.runsInFlight(), "two engines, one run");
        a.samples(5, true);
        b.samples(3, false);
        a.ends();
        assertEquals(0, reports(), "engine b is still running");
        assertFalse(Files.exists(work.resolve("report.html")));
        b.samples(2, true);
        b.ends();

        assertEquals(1, reports(), "one run, one report");
        assertSamples("report.json", 10, 3);
        assertEquals(inFlightBefore, WebInsightReportListener.runsInFlight());
    }

    @Test
    void anEngineThatEndsBeforeTheNextOneStartedIsStillInTheSameReport() throws IOException {
        // A short test: engine a is done while engine b, already turned on, still gets its test over the network.
        HashTree plan = planOf(listener("report.html"));
        Engine a = new Engine("10.0.0.1:1099", plan);
        Engine b = new Engine("10.0.0.2:1099", plan);
        a.turnedOn().starts();
        b.turnedOn();
        a.samples(4, true).ends();
        assertEquals(0, reports(), "engine b has not started yet");
        b.starts().samples(6, true).ends();

        assertEquals(1, reports());
        assertSamples("report.json", 10, 0);
        assertEquals(inFlightBefore, WebInsightReportListener.runsInFlight());
    }

    @Test
    void withoutAGuiTheRunWaitsForEveryEngineJMeterConfigured() throws IOException {
        // The same, with engine b not even turned on when a is done: JMeter turns each on in its turn.
        String before = System.getProperty(JMeter.JMETER_NON_GUI);
        System.setProperty(JMeter.JMETER_NON_GUI, "true");
        try {
            HashTree plan = planOf(listener("report.html"));
            Engine a = new Engine("10.0.0.1:1099", plan);
            Engine b = new Engine("10.0.0.2:1099", plan);
            a.turnedOn().starts().samples(4, true).ends();
            assertEquals(0, reports(), "engine b has not started yet");
            b.turnedOn().starts().samples(6, true).ends();
            assertEquals(1, reports());
            assertSamples("report.json", 10, 0);

            // A run on this computer is not held up by a copy that never runs.
            WebInsightReportListener local = listener("local.html");
            WebInsightReportListener copy = (WebInsightReportListener) local.clone();
            local.clone();
            copy.testStarted("");
            copy.testEnded("");
            assertEquals(2, reports());
        } finally {
            if (before == null) {
                System.clearProperty(JMeter.JMETER_NON_GUI);
            } else {
                System.setProperty(JMeter.JMETER_NON_GUI, before);
            }
        }
    }

    @Test
    void aCopyTurnedOnAgainWhileItRunsIsNotWaitedFor() throws IOException {
        Engine local = new Engine("", planOf(listener("report.html")));
        local.turnedOn().starts().turnedOn().samples(2, true).ends();
        assertEquals(1, reports());
        assertSamples("report.json", 2, 0);
    }

    @Test
    void anEngineThatDiesLeavesNoReport() {
        HashTree plan = planOf(listener("report.html"));
        Engine a = new Engine("10.0.0.1:1099", plan);
        Engine b = new Engine("10.0.0.2:1099", plan);
        a.turnedOn().starts();
        b.turnedOn().starts();
        a.samples(5, true);
        b.samples(3, true);   // and then its JVM is gone: no testEnded
        a.ends();

        assertEquals(0, reports(), "a report of engine a alone would read as the whole run");
        assertFalse(Files.exists(work.resolve("report.html")));
        assertFalse(Files.exists(work.resolve("report.json")));
        b.ends();   // only so JMeter's own count of open results files is back to 0 for the next test
    }

    @Test
    void aRunAfterADeadEngineIsARunOfItsOwn() throws IOException {
        // The GUI's Remote Start All, pressed again in the same session.
        HashTree plan = planOf(listener("report.html"));
        Engine deadB = new Engine("10.0.0.2:1099", plan);
        Engine a = new Engine("10.0.0.1:1099", plan);
        deadB.turnedOn().starts().samples(7, true);
        a.turnedOn().starts().samples(5, true).ends();
        assertEquals(0, reports());

        Engine again = new Engine("10.0.0.1:1099", plan);
        Engine againB = new Engine("10.0.0.2:1099", plan);
        again.turnedOn().starts().samples(2, true);
        againB.turnedOn().starts().samples(1, true);
        again.ends();
        againB.ends();
        assertEquals(1, reports());
        assertSamples("report.json", 3, 0);
        deadB.ends();   // JMeter's own count of open results files, as above
    }

    // ---- Remote Start All with an engine that was busy: JMeter turned its copy on, and it never starts ----

    /** Waits for a report another thread writes, 10 seconds at most. */
    private void waitForReports(int count) throws InterruptedException {
        for (int i = 0; i < 200 && reports() < count; i++) {
            Thread.sleep(50);
        }
        // the report is announced before the run counts as over
        for (int i = 0; i < 200 && WebInsightReportListener.runsInFlight() != inFlightBefore; i++) {
            Thread.sleep(50);
        }
        assertEquals(count, reports());
        assertEquals(inFlightBefore, WebInsightReportListener.runsInFlight(), "the Rebuild button is free again");
    }

    @Test
    void anEngineThatNeverStartsIsNotWaitedForForEver() throws Exception {
        limitToStart(400);
        HashTree plan = planOf(listener("report.html"));
        Engine busy = new Engine("10.0.0.1:1099", plan);
        Engine b = new Engine("10.0.0.2:1099", plan);
        busy.turnedOn();
        b.turnedOn().starts().samples(5, true).ends();
        assertEquals(0, reports(), "the other engine may still be starting");

        waitForReports(1);
        assertSamples("report.json", 5, 0);
    }

    @Test
    void anEngineThatNeverStartedHoldsUpNothingOnceTheRunWasLongEnough() throws Exception {
        limitToStart(100);
        HashTree plan = planOf(listener("report.html"));
        Engine busy = new Engine("10.0.0.1:1099", plan);
        Engine b = new Engine("10.0.0.2:1099", plan);
        busy.turnedOn();
        b.turnedOn().starts().samples(5, true);
        Thread.sleep(200);
        b.ends();
        assertEquals(1, reports(), "written as the last engine that ran ends");
        assertSamples("report.json", 5, 0);
        assertEquals(inFlightBefore, WebInsightReportListener.runsInFlight());
    }

    @Test
    void anEngineThatStartsWithinTheLimitIsPartOfTheRun() throws Exception {
        limitToStart(600);
        HashTree plan = planOf(listener("report.html"));
        Engine a = new Engine("10.0.0.1:1099", plan);
        Engine b = new Engine("10.0.0.2:1099", plan);
        a.turnedOn().starts();
        b.turnedOn();
        a.samples(4, true).ends();
        b.starts().samples(6, true);
        Thread.sleep(900);
        assertEquals(0, reports(), "engine b is running");
        b.ends();
        assertEquals(1, reports());
        assertSamples("report.json", 10, 0);
        assertEquals(inFlightBefore, WebInsightReportListener.runsInFlight());
    }

    // ---- the tester starts again while the first run still waits for the engine that was busy ----

    /** Remote Start All with one engine busy: the other one runs to its end, and the run waits for the first. */
    private void runThatWaits(HashTree plan, int samples) {
        int before = reports();
        Engine busy = new Engine("10.0.0.1:1099", plan);
        Engine b = new Engine("10.0.0.2:1099", plan);
        busy.turnedOn();
        b.turnedOn().starts().samples(samples, true).ends();
        assertEquals(before, reports(), "the busy engine may still start");
    }

    private void assertLastRunIs(String json, WebInsightReportListener shown) throws IOException {
        assertNotNull(shown.getLastRun());
        assertEquals(summary(json).get("runId").asText(), shown.getLastRun().runId(), "the Rebuild button's run");
    }

    @Test
    void theNextRunsReportIsNotReplacedWhenTheFirstRunsWaitIsOver() throws Exception {
        limitToStart(700);
        WebInsightReportListener shown = listener("report.html");
        HashTree plan = planOf(shown);
        runThatWaits(plan, 5);
        Engine a = new Engine("10.0.0.1:1099", plan);
        Engine b = new Engine("10.0.0.2:1099", plan);
        a.turnedOn().starts();
        b.turnedOn().starts();
        a.samples(6, true).ends();
        b.samples(6, true).ends();
        assertSamples("report.json", 12, 0);

        waitForReports(2);
        Thread.sleep(1000);   // longer than the first run would have waited
        assertEquals(2, reports());
        assertSamples("report.json", 12, 0);
        assertLastRunIs("report.json", shown);
    }

    @Test
    void theFirstRunsReportIsWrittenBeforeTheNextRunBegins() throws IOException {
        // Nothing here waits for the 30 seconds.
        WebInsightReportListener shown = listener("report.html");
        HashTree plan = planOf(shown);
        runThatWaits(plan, 5);

        Engine a = new Engine("10.0.0.1:1099", plan);
        Engine b = new Engine("10.0.0.2:1099", plan);
        a.turnedOn();
        assertEquals(0, reports(), "this engine may be busy as well, and then no new run begins");
        a.starts();
        assertEquals(1, reports());
        assertSamples("report.json", 5, 0);
        assertNull(shown.getLastRun(), "a new run is going");
        assertEquals(inFlightBefore + 1, WebInsightReportListener.runsInFlight());
        b.turnedOn().starts();
        a.samples(6, true).ends();
        b.samples(6, true).ends();
        assertEquals(2, reports());
        assertSamples("report.json", 12, 0);
        assertLastRunIs("report.json", shown);
        assertEquals(inFlightBefore, WebInsightReportListener.runsInFlight());
    }

    @Test
    void aNextRunWithAnotherReportNameLeavesBothReports() throws IOException {
        WebInsightReportListener shown = listener("first.html");
        runThatWaits(planOf(shown), 5);
        shown.setProperty(WebInsightReportListener.REPORT_FILENAME, "second.html");
        new Engine("10.0.0.2:1099", planOf(shown)).turnedOn().starts().samples(7, true).ends();

        assertEquals(2, reports());
        assertSamples("first.json", 5, 0);
        assertSamples("second.json", 7, 0);
        assertLastRunIs("second.json", shown);
    }

    @Test
    void aRunOnThisComputerAfterItIsTheNextRunToo() throws IOException {
        WebInsightReportListener shown = listener("report.html");
        HashTree plan = planOf(shown);
        runThatWaits(plan, 5);
        Engine local = new Engine("", plan).turnedOn().starts();
        assertEquals(1, reports());
        assertSamples("report.json", 5, 0);
        local.samples(3, true).ends();
        assertEquals(2, reports());
        assertSamples("report.json", 3, 0);
        assertLastRunIs("report.json", shown);
    }

    @Test
    void anotherListenersRunIsTheNextRunToo() throws IOException {
        // The tester opened another test plan in the meantime.
        runThatWaits(planOf(listener("report.html")), 5);
        WebInsightReportListener other = listener("report.html");
        new Engine("", planOf(other)).turnedOn().starts().samples(3, true).ends();
        assertEquals(2, reports());
        assertSamples("report.json", 3, 0);
        assertLastRunIs("report.json", other);
    }

    @Test
    void threeStartsInARowLeaveTheThirdRunsReport() throws IOException {
        WebInsightReportListener shown = listener("report.html");
        HashTree plan = planOf(shown);
        runThatWaits(plan, 5);
        Engine busyAgain = new Engine("10.0.0.1:1099", plan);
        Engine b = new Engine("10.0.0.2:1099", plan);
        busyAgain.turnedOn();
        b.turnedOn().starts().samples(7, true).ends();
        assertEquals(1, reports(), "the first run's; the second one waits now");
        assertSamples("report.json", 5, 0);
        Engine third = new Engine("10.0.0.2:1099", plan).turnedOn().starts();
        assertEquals(2, reports());
        assertSamples("report.json", 7, 0);
        third.samples(9, true).ends();
        assertEquals(3, reports());
        assertSamples("report.json", 9, 0);
        assertLastRunIs("report.json", shown);
        assertEquals(inFlightBefore, WebInsightReportListener.runsInFlight());
    }

    @Test
    void aRunThatEndsAfterTheNextOneBeganDoesNotWait() throws IOException {
        // Started on this computer while the first run's engine was still at work, and ended after it.
        HashTree plan = planOf(listener("first.html"));
        Engine busy = new Engine("10.0.0.1:1099", plan);
        Engine b = new Engine("10.0.0.2:1099", plan);
        busy.turnedOn();
        b.turnedOn().starts().samples(5, true);
        Engine local = new Engine("", planOf(listener("second.html"))).turnedOn().starts();
        b.ends();
        assertEquals(1, reports());
        assertSamples("first.json", 5, 0);
        local.samples(3, true).ends();
        assertEquals(2, reports());
        assertSamples("second.json", 3, 0);
    }

    @Test
    void anEngineOfTheSameRunThatStartsLateIsNoNextRunForAnyListener() throws IOException {
        // Two listeners in one plan: the late engine starts the first one's copy before the second one's.
        HashTree plan = planOf(listener("first.html"), listener("second.html"));
        Engine a = new Engine("10.0.0.1:1099", plan);
        Engine b = new Engine("10.0.0.2:1099", plan);
        a.turnedOn().starts();
        b.turnedOn();
        a.samples(4, true).ends();
        b.starts();
        assertEquals(0, reports(), "one run, and it goes on");
        b.samples(6, true).ends();
        assertEquals(2, reports());
        assertSamples("first.json", 10, 0);
        assertSamples("second.json", 10, 0);
        assertEquals(inFlightBefore, WebInsightReportListener.runsInFlight());
    }

    @Test
    void closingJMeterWritesTheReportOfARunThatWaits() throws IOException {
        runThatWaits(planOf(listener("report.html")), 5);
        WebInsightReportListener.jmeterCloses();   // what the JVM's shutdown hook calls
        assertEquals(1, reports());
        assertSamples("report.json", 5, 0);
        WebInsightReportListener.jmeterCloses();
        assertEquals(1, reports(), "nothing waits any more");
        assertEquals(inFlightBefore, WebInsightReportListener.runsInFlight());
    }

    @Test
    void aStartThatMeetsTheFirstRunsReportBeingWrittenWaitsForIt() throws Exception {
        // The 30 seconds are just over: the report is half written when the new run starts.
        limitToStart(200);
        java.util.concurrent.CountDownLatch writing = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch goOn = new java.util.concurrent.CountDownLatch(1);
        System.setOut(new PrintStream(console, true, StandardCharsets.UTF_8) {
            @Override
            public void println(String line) {
                if (writing.getCount() > 0) {
                    writing.countDown();
                    try {
                        goOn.await(20, java.util.concurrent.TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
                super.println(line);
            }
        });
        WebInsightReportListener shown = listener("report.html");
        HashTree plan = planOf(shown);
        runThatWaits(plan, 5);
        assertTrue(writing.await(20, java.util.concurrent.TimeUnit.SECONDS));
        Engine a = new Engine("10.0.0.2:1099", plan).turnedOn();
        Thread start = new Thread(a::starts);
        start.start();
        start.join(500);
        boolean waited = start.isAlive();
        goOn.countDown();
        start.join(20_000);
        assertTrue(waited, "the new run begins once the older one's report is out");
        assertNull(shown.getLastRun(), "and the older one is not the last run any more");
        assertEquals(inFlightBefore + 1, WebInsightReportListener.runsInFlight());
        a.samples(9, true).ends();
        assertEquals(2, reports());
        assertSamples("report.json", 9, 0);
        assertLastRunIs("report.json", shown);
        assertEquals(inFlightBefore, WebInsightReportListener.runsInFlight());
    }

    @Test
    void aListenerPastedInTheEditorDoesNotKeepTheRunOfItsOriginalInMemory() throws Exception {
        WebInsightReportListener shown = listener("report.html");
        WebInsightReportListener pasted = (WebInsightReportListener) shown.clone();
        java.lang.ref.WeakReference<WebInsightReportListener> ran = aFinishedRunOf(shown);
        assertEquals(1, reports());
        for (int i = 0; i < 50 && ran.get() != null; i++) {
            System.gc();
            Thread.sleep(20);
        }
        assertNull(ran.get(), "the copy that ran, and its statistics, are free");
        assertNull(pasted.getLastRun());
    }

    private static java.lang.ref.WeakReference<WebInsightReportListener> aFinishedRunOf(WebInsightReportListener shown) {
        Engine local = new Engine("", planOf(shown));
        local.turnedOn().starts().samples(3, true).ends();
        return new java.lang.ref.WeakReference<>(local.listeners.get(0));
    }

    @Test
    void aStartThatFailedOnEveryEngineDoesNotHoldUpTheNextRun() throws IOException {
        // Every engine was busy: each copy was turned on and none started.
        HashTree plan = planOf(listener("report.html"));
        new Engine("10.0.0.1:1099", plan).turnedOn();
        new Engine("10.0.0.2:1099", plan).turnedOn();

        Engine a = new Engine("10.0.0.1:1099", plan);
        a.turnedOn().starts().samples(2, true).ends();
        assertEquals(1, reports());
        assertSamples("report.json", 2, 0);
    }

    @Test
    void twoListenersInOnePlanKeepAReportEach() throws IOException {
        HashTree plan = planOf(listener("first.html"), listener("second.html"));
        Engine a = new Engine("10.0.0.1:1099", plan);
        Engine b = new Engine("10.0.0.2:1099", plan);
        a.turnedOn().starts();
        b.turnedOn().starts();
        a.samples(5, true).ends();
        b.samples(3, true).ends();

        assertEquals(2, reports());
        assertSamples("first.json", 8, 0);
        assertSamples("second.json", 8, 0);
    }

    @Test
    void aListenerCopiedInTheEditorDoesNotHoldUpTheRunOfItsOriginal() throws IOException {
        // Copy and paste clone the element as well; the pasted copy never runs itself.
        WebInsightReportListener shown = listener("report.html");
        WebInsightReportListener pasted = (WebInsightReportListener) shown.clone();
        Engine a = new Engine("10.0.0.1:1099", planOf(shown));
        a.turnedOn().starts().samples(5, true).ends();
        assertEquals(1, reports());
        assertSamples("report.json", 5, 0);
        assertNotNull(shown.getLastRun());
        assertNull(pasted.getLastRun());

        // and the pasted one runs on its own, with a run memory of its own
        pasted.setProperty(WebInsightReportListener.REPORT_FILENAME, "pasted.html");
        new Engine("10.0.0.1:1099", planOf(pasted)).turnedOn().starts().samples(3, true).ends();
        assertEquals(2, reports());
        assertSamples("pasted.json", 3, 0);
        assertNotNull(pasted.getLastRun());
    }

    @Test
    void theOriginalKnowsTheRunOfAllItsEngines() {
        WebInsightReportListener shown = listener("report.html");
        HashTree plan = planOf(shown);
        Engine a = new Engine("10.0.0.1:1099", plan);
        Engine b = new Engine("10.0.0.2:1099", plan);
        a.turnedOn().starts();
        b.turnedOn().starts();
        a.samples(1, true).ends();
        assertNull(shown.getLastRun(), "the run is still going");
        b.samples(1, true).ends();
        assertNotNull(shown.getLastRun(), "the Rebuild button has a run to rebuild");
    }

    @Test
    void theRecordedRunDataHoldsEveryEnginesSamples() throws IOException {
        String before = JMeterUtils.getProperty("webinsight.report.rundata");
        JMeterUtils.setProperty("webinsight.report.rundata", "true");
        try {
            HashTree plan = planOf(listener("report.html"));
            Engine a = new Engine("10.0.0.1:1099", plan);
            Engine b = new Engine("10.0.0.2:1099", plan);
            a.turnedOn().starts();
            b.turnedOn().starts();
            a.samples(5, true).ends();
            b.samples(3, true).ends();
        } finally {
            if (before == null) {
                JMeterUtils.getJMeterProperties().remove("webinsight.report.rundata");
            } else {
                JMeterUtils.setProperty("webinsight.report.rundata", before);
            }
        }
        try (BufferedReader read = new BufferedReader(new InputStreamReader(new GZIPInputStream(
                Files.newInputStream(work.resolve("report-run-data.jsonl.gz"))), StandardCharsets.UTF_8))) {
            assertEquals(8, read.lines().filter(line -> line.contains("\"type\":\"sample\"")).count());
        }
    }

    /**
     * F-290: engines of 3 and 4 threads are a run of 7, whichever way its report is made. The rows are a real run's
     * ({@code test-plans/goldens/distributed.jtl}): each has its own engine's count, 4 at most.
     */
    @Test
    void everyReportOfTheRunCountsTheThreadsOfAllItsEngines() throws IOException {
        List<String> rows = Files.readAllLines(Path.of("../test-plans/goldens/distributed.jtl"));
        Path rules = Path.of("../test-plans/goldens/gate-distributed.json").toAbsolutePath();
        Map<String, String> given = Map.of("webinsight.report.rundata", "true", "webinsight.report.junit", "true",
                "webinsight.report.annotations", rules.toString());
        given.forEach(JMeterUtils::setProperty);
        WebInsightReportListener shown = listener("report.html");
        shown.setFilename(work.resolve("results.jtl").toString());
        try {
            HashTree plan = planOf(shown);
            Engine three = new Engine("127.0.0.1:47301", plan);
            Engine four = new Engine("127.0.0.1:47311", plan);
            three.turnedOn().starts();
            four.turnedOn().starts();
            // One engine's samples after the other's: the controller receives them in batches, in no order
            four.receives(rows);
            three.receives(rows);
            three.ends();
            four.ends();
        } finally {
            given.keySet().forEach(name -> JMeterUtils.getJMeterProperties().remove(name));
        }

        assertSamples("report.json", 210, 0);
        JsonNode asserts = summary("report.json").get("assertions");
        assertEquals(List.of("PASS", "PASS", "FAIL"),
                List.of(asserts.get(0).get("status").asText(), asserts.get(1).get("status").asText(),
                        asserts.get(2).get("status").asText()), "on fail lt 7, gt 7 and gte 7");
        assertEquals(7, asserts.get(2).path("attainment").path("actual").asInt(), "the CI/CD JSON's number");
        assertTrue(Files.readString(work.resolve("report.xml")).contains("maxThreads"), "the JUnit XML's failure");
        String html = Files.readString(work.resolve("report.html"));
        assertTrue(html.contains("<div class=\"card-value\">7</div>"), "the Max Threads card");
        assertTrue(html.replace("\\\"", "\"").contains("\"maxThreads\":7,"), "the page's own judge");

        // The same run rebuilt: from the results file, as jmeter -g and the Rebuild button do, and from run data
        Function<String, String> settings = name -> null;
        ReportData results = ReportRebuild.parse(work.resolve("results.jtl").toFile(),
                ReportRebuild.configuration(work.toFile(), settings, ignored -> { }), settings);
        ReportData runData = ReportRebuild.parseRunData(work.resolve("report-run-data.jsonl.gz").toFile(),
                ReportRebuild.configuration(work.toFile(), settings, ignored -> { }), settings);
        assertEquals(7, results.getMetadata().getTotalThreads(), "from the results file");
        assertEquals(7, runData.getMetadata().getTotalThreads(), "from run data");
        assertEquals(List.of(7, 7, 7), threads(results).subList(0, 3), "the line, second by second");
        assertEquals(threads(results), threads(runData));
        assertTrue(html.replace("\\\"", "\"").contains("\"activeThreads\":" + threads(results).toString().replace(" ", "")),
                "the page draws " + threads(results));
    }

    /** F-290 and F-288 together: a run that waits, the next one, and an engine that starts the first run after all. */
    @Test
    void eachRunCountsTheThreadsOfItsOwnEngines() throws IOException {
        List<String> rows = Files.readAllLines(Path.of("../test-plans/goldens/distributed.jtl"));
        WebInsightReportListener shown = listener("first.html");
        HashTree plan = planOf(shown);
        Engine busy = new Engine("127.0.0.1:47301", plan);
        Engine four = new Engine("127.0.0.1:47311", plan);
        busy.turnedOn();
        four.turnedOn().starts().receives(rows);
        four.ends();
        assertEquals(0, reports(), "the busy engine may still start");

        shown.setProperty(WebInsightReportListener.REPORT_FILENAME, "second.html");
        HashTree nextPlan = planOf(shown);
        Engine threeAgain = new Engine("127.0.0.1:47301", nextPlan);
        Engine fourAgain = new Engine("127.0.0.1:47311", nextPlan);
        threeAgain.turnedOn().starts();
        assertEquals(1, reports(), "the first run's report, before the next run begins");
        assertMaxThreads(4, "first.html");
        threeAgain.receives(rows);
        fourAgain.turnedOn().starts();
        busy.starts();   // a run of its own now, beside the second one and under the same engine's name
        busy.receives(rows);
        fourAgain.receives(rows);
        threeAgain.ends();
        fourAgain.ends();
        assertMaxThreads(7, "second.html");
        assertMaxThreads(4, "first.html");
        busy.ends();
        assertMaxThreads(3, "first.html");
        assertMaxThreads(7, "second.html");
        assertEquals(3, reports());
    }

    private void assertMaxThreads(int expected, String report) throws IOException {
        String html = Files.readString(work.resolve(report));
        assertTrue(html.contains("<div class=\"card-value\">" + expected + "</div>"), "the Max Threads card of " + report);
        assertTrue(html.replace("\\\"", "\"").contains("\"maxThreads\":" + expected + ","), "the asserts' number of " + report);
    }

    /** The listener knows which engine sent a sample, so it needs no names, and its run data says it too. */
    @Test
    void enginesWhoseThreadsAScriptRenamedAreStillCounted() throws IOException {
        List<String> rows = Files.readAllLines(Path.of("../test-plans/goldens/distributed.jtl"));
        JMeterUtils.setProperty("webinsight.report.rundata", "true");
        try {
            HashTree plan = planOf(listener("report.html"));
            Engine three = new Engine("127.0.0.1:47301", plan);
            Engine four = new Engine("127.0.0.1:47311", plan);
            three.rename = "alice";
            four.rename = "bob";
            three.turnedOn().starts();
            four.turnedOn().starts();
            three.receives(rows);
            four.receives(rows);
            three.ends();
            four.ends();
        } finally {
            JMeterUtils.getJMeterProperties().remove("webinsight.report.rundata");
        }
        assertTrue(Files.readString(work.resolve("report.html")).contains("<div class=\"card-value\">7</div>"), "the Max Threads card");
        ReportData runData = ReportRebuild.parseRunData(work.resolve("report-run-data.jsonl.gz").toFile(),
                ReportRebuild.configuration(work.toFile(), name -> null, ignored -> { }), name -> null);
        assertEquals(7, runData.getMetadata().getTotalThreads(), "from run data");
    }

    /** A run on this computer whose script gives each request a user's name ({@code prev.setThreadName}). */
    @Test
    void aRunOnOneJMeterCountsItsOwnThreadsWhateverTheyAreCalled() throws IOException {
        Path rules = Path.of("../test-plans/goldens/gate-distributed.json").toAbsolutePath();
        Map<String, String> given = Map.of("webinsight.report.rundata", "true", "webinsight.report.annotations", rules.toString());
        given.forEach(JMeterUtils::setProperty);
        WebInsightReportListener shown = listener("report.html");
        shown.setFilename(work.resolve("results.jtl").toString());
        try {
            Engine local = new Engine("", planOf(shown));
            local.turnedOn().starts();
            for (int i = 0; i < 1000; i++) {
                SampleResult result = SampleResult.createTestSample(1_700_000_000_000L + i / 5 * 100 + i % 5 * 7,
                        1_700_000_000_100L + i / 5 * 100 + i % 5 * 7);
                result.setSampleLabel("GET /a");
                result.setSuccessful(true);
                result.setThreadName("user" + (i % 20 + 1) + "-Users 1-" + (i % 5 + 1));
                result.setGroupThreads(5);
                result.setAllThreads(5);
                local.listeners.forEach(l -> l.sampleOccurred(new SampleEvent(result, "Users")));
            }
            local.ends();
        } finally {
            given.keySet().forEach(name -> JMeterUtils.getJMeterProperties().remove(name));
        }
        assertEquals("FAIL", summary("report.json").get("assertions").get(0).get("status").asText(), "5 threads on fail lt 7");
        assertTrue(Files.readString(work.resolve("report.html")).contains("<div class=\"card-value\">5</div>"), "the Max Threads card");
        ReportConfiguration config = ReportRebuild.configuration(work.toFile(), name -> null, ignored -> { });
        assertEquals(5, ReportRebuild.parse(work.resolve("results.jtl").toFile(), config, name -> null)
                .getMetadata().getTotalThreads(), "from the results file");
        assertEquals(5, ReportRebuild.parseRunData(work.resolve("report-run-data.jsonl.gz").toFile(), config, name -> null)
                .getMetadata().getTotalThreads(), "from run data");
    }

    /** Whoever reads only the terminal or the JUnit report learns why the rule decided nothing: the exit code is 0. */
    @Test
    void theTerminalAndTheJunitReportSayWhyThereIsNoCount() throws IOException {
        List<String> rows = new ArrayList<>(List.of("timeStamp,elapsed,label,responseCode,threadName,success,allThreads"));
        for (int i = 0; i < 360; i++) {
            boolean first = i % 9 < 5;
            rows.add((1_700_000_000_000L + i / 9 * 100 + (first ? 0 : 30)) + ",100,GET /a,200," + (first
                    ? "10.0.0.1:1099-Load 1-" + (i % 9 + 1) + ",true,5" : "10.0.0.2:1099-Check 2-" + (i % 9 - 4) + ",true,4"));
        }
        Path file = Files.write(work.resolve("own-groups.jtl"), rows);
        Map<String, String> settings = Map.of("webinsight.report.junit", "true", "webinsight.report.filename", "report.html",
                "webinsight.report.annotations", Path.of("../test-plans/goldens/gate-distributed.json").toAbsolutePath().toString());
        List<String> said = new ArrayList<>();
        ReportConfiguration config = ReportRebuild.configuration(work.toFile(), settings::get, said::add);
        ReportRebuild.generateAndAnnounce(config, ReportRebuild.parse(file.toFile(), config, settings::get), null, System.out, null);

        assertEquals(1, said.size(), () -> "one warning: " + said);
        assertTrue(said.get(0).startsWith("The samples look like those of several JMeter engines that the data does not tell apart"), said.get(0));
        String junit = Files.readString(work.resolve("report.xml"));
        assertTrue(junit.contains("<skipped message=\"rule could not be measured in this run: the samples look like those of several engines "
                + "that the data does not tell apart, so their threads cannot be added up\""), junit);
        assertEquals("NOT_JUDGED", summary("report.json").get("assertions").get(0).get("status").asText());
    }

    /** Two computers in one file, and nothing shows that they ran together: the number may be too low, and the terminal says so. */
    @Test
    void theTerminalSaysThatNotAllComputersAreAddedUp() throws IOException {
        List<String> rows = new ArrayList<>(List.of("timeStamp,elapsed,label,responseCode,threadName,success,allThreads,Hostname"));
        for (int i = 0; i < 10; i++) {
            rows.add((1_700_000_000_000L + i * 5000) + ",100,GET /a,200,Users 1-1,true," + (i % 2 == 0 ? "3,load-1" : "4,load-2"));
        }
        Path file = Files.write(work.resolve("few-requests.jtl"), rows);
        List<String> said = new ArrayList<>();
        Map<String, String> settings = Map.of("webinsight.report.filename", "report.html");
        ReportConfiguration config = ReportRebuild.configuration(work.toFile(), settings::get, said::add);
        ReportRebuild.generateAndAnnounce(config, ReportRebuild.parse(file.toFile(), config, settings::get), null, System.out, null);
        assertEquals(1, said.size(), () -> "one line: " + said);
        assertTrue(said.get(0).startsWith("The samples name several computers (Hostname) but do not show that all of them ran"), said.get(0));
        assertTrue(Files.readString(work.resolve("report.html")).contains("<div class=\"card-value\">4</div>"), "the Max Threads card");
    }

    private static List<Integer> threads(ReportData data) {
        return data.getTimeSeries().stream().map(TimeSeriesBucket::getActiveThreads).collect(Collectors.toList());
    }

    /** A results filename that is a function: a new value on every read, as {@code ${__time(HHmmssSSS)}} would be. */
    public static final class TickingFilename extends WebInsightReportListener {
        private static final long serialVersionUID = 1L;
        static Path dir;
        static int reads;

        @Override
        public String getPropertyAsString(String key) {
            if (ResultCollector.FILENAME.equals(key)) {
                return dir.resolve("results-" + (++reads) + ".jtl").toString();
            }
            return super.getPropertyAsString(key);
        }
    }

    @Test
    void theEnginesShareOneResultsFileWhenItsNameIsAFunction() throws IOException {
        TickingFilename.dir = work;
        TickingFilename.reads = 0;
        WebInsightReportListener shown = new TickingFilename();
        shown.setProperty(WebInsightReportListener.REPORT_OUTPUT_DIR, work.toString());
        shown.setProperty(WebInsightReportListener.REPORT_FILENAME, "report.html");
        HashTree plan = planOf(shown);
        Engine a = new Engine("10.0.0.1:1099", plan);
        Engine b = new Engine("10.0.0.2:1099", plan);
        a.turnedOn().starts();
        b.turnedOn().starts();
        a.samples(5, true).ends();
        b.samples(3, true).ends();

        try (Stream<Path> files = Files.list(work)) {
            List<Path> results = files.filter(p -> p.toString().endsWith(".jtl")).collect(Collectors.toList());
            assertEquals(1, results.size(), "one run, one results file: " + results);
            assertEquals(1 + 8, Files.readAllLines(results.get(0)).size(), "the header and a row for every sample");
            assertEquals(results.get(0).toFile().getAbsoluteFile(), shown.getLastRun().jtl());
        }
    }
}
