package com.jmeterwebinsightreport.core.stats;

import com.jmeterwebinsightreport.core.model.*;
import com.jmeterwebinsightreport.core.rundata.RunSample;
import com.jmeterwebinsightreport.core.rundata.SampleFeed;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class LiveStatisticsEngineTest {

    private LiveStatisticsEngine engine;

    @BeforeEach
    void setUp() {
        engine = new LiveStatisticsEngine();
    }

    /** A sub-result, as the listener records one: it reached the listener inside its parent's sample,
     *  so it is no sample of the whole run's (a transaction's request, a nested transaction). */
    private void recordChild(String name, long responseTime, boolean ok, long bytes, long sent, long ts,
                             long connect, long latency) {
        engine.recordSample(name, responseTime, ok, bytes, sent, ts, ts + responseTime, connect, latency,
                1, ok ? 0 : 1, false);
    }

    @Test
    void recordSample_incrementsSampleCount() {
        long ts = 1700000000000L;
        for (int i = 0; i < 10; i++) {
            engine.recordSample("Sampler1", 100 + i, true, 500, 100, ts + i * 100, 5, 10);
        }

        List<SamplerStatistics> stats = engine.getStatisticsSnapshot();
        assertEquals(1, stats.size());
        assertEquals(10, stats.get(0).getSampleCount());
    }

    @Test
    void recordSample_tracksMinMaxResponseTime() {
        long ts = 1700000000000L;
        engine.recordSample("Sampler1", 50, true, 500, 100, ts, 5, 10);
        engine.recordSample("Sampler1", 200, true, 500, 100, ts + 100, 5, 10);
        engine.recordSample("Sampler1", 100, true, 500, 100, ts + 200, 5, 10);

        SamplerStatistics stat = engine.getStatisticsSnapshot().get(0);
        assertEquals(50.0, stat.getMinResponseTime(), 0.01);
        assertEquals(200.0, stat.getMaxResponseTime(), 0.01);
    }

    /**
     * X1, the listener's path. Every sample at 0 ms gave a max of 4.9E-324 - Double.MIN_VALUE, the
     * smallest positive double, taken for the most negative - so {@code max gt 0} FAILed a sampler
     * that never took a millisecond. Compared exactly: a tolerance would pass the bug.
     */
    @Test
    void recordSample_allZeroSamplerHasMaxZero() {
        long ts = 1700000000000L;
        for (int i = 0; i < 3; i++) {
            engine.recordSample("Zero", 0, true, 500, 100, ts + i * 100, 0, 0);
        }

        SamplerStatistics stat = engine.getStatisticsSnapshot().get(0);
        assertEquals(0.0, stat.getMaxResponseTime(), "no sample took 4.9E-324 ms");
        assertEquals(0.0, stat.getMinResponseTime());
    }

    @Test
    void recordSample_calculatesMean() {
        long ts = 1700000000000L;
        // Response times: 100, 200, 300 → mean = 200
        engine.recordSample("Sampler1", 100, true, 500, 100, ts, 5, 10);
        engine.recordSample("Sampler1", 200, true, 500, 100, ts + 100, 5, 10);
        engine.recordSample("Sampler1", 300, true, 500, 100, ts + 200, 5, 10);

        SamplerStatistics stat = engine.getStatisticsSnapshot().get(0);
        assertEquals(200.0, stat.getMeanResponseTime(), 0.01);
    }

    @Test
    void recordSample_tracksErrorCount() {
        long ts = 1700000000000L;
        engine.recordSample("Sampler1", 100, true, 500, 100, ts, 5, 10);
        engine.recordSample("Sampler1", 100, true, 500, 100, ts + 100, 5, 10);
        engine.recordSample("Sampler1", 100, true, 500, 100, ts + 200, 5, 10);
        engine.recordSample("Sampler1", 100, false, 500, 100, ts + 300, 5, 10);
        engine.recordSample("Sampler1", 100, false, 500, 100, ts + 400, 5, 10);

        SamplerStatistics stat = engine.getStatisticsSnapshot().get(0);
        assertEquals(2, stat.getErrorCount());
        assertEquals(40.0, stat.getErrorRate(), 0.01); // 2/5 = 40%
    }

    @Test
    void recordSample_tracksBytesReceivedSent() {
        long ts = 1700000000000L;
        engine.recordSample("Sampler1", 100, true, 500, 100, ts, 5, 10);
        engine.recordSample("Sampler1", 100, true, 700, 200, ts + 100, 5, 10);
        engine.recordSample("Sampler1", 100, true, 300, 50, ts + 200, 5, 10);

        SamplerStatistics stat = engine.getStatisticsSnapshot().get(0);
        assertEquals(1500.0, stat.getTotalReceivedBytes(), 0.01);
        assertEquals(350.0, stat.getTotalSentBytes(), 0.01);
    }

    @Test
    void recordSample_tracksConnectTimeAndLatency() {
        long ts = 1700000000000L;
        engine.recordSample("Sampler1", 100, true, 500, 100, ts, 10, 20);
        engine.recordSample("Sampler1", 100, true, 500, 100, ts + 100, 30, 40);

        SamplerStatistics stat = engine.getStatisticsSnapshot().get(0);
        assertEquals(20.0, stat.getMeanConnectTime(), 0.01); // (10+30)/2
        assertEquals(30.0, stat.getMeanLatency(), 0.01); // (20+40)/2
    }

    @Test
    void recordSample_createsTimeBuckets() {
        // Samples 2 seconds apart should land in different 1-second buckets
        long ts = 1700000000000L;
        engine.recordSample("Sampler1", 100, true, 500, 100, ts, 5, 10);
        engine.recordSample("Sampler1", 100, true, 500, 100, ts + 2000, 5, 10);

        List<TimeSeriesBucket> buckets = engine.getTimeSeries();
        assertTrue(buckets.size() >= 2, "Expected at least 2 time buckets for samples 2 seconds apart");
    }

    @Test
    void recordSample_multipleSamplers() {
        long ts = 1700000000000L;
        engine.recordSample("Sampler1", 100, true, 500, 100, ts, 5, 10);
        engine.recordSample("Sampler2", 200, true, 600, 200, ts + 100, 5, 10);

        List<SamplerStatistics> stats = engine.getStatisticsSnapshot();
        assertEquals(2, stats.size());
    }

    /**
     * SF38: the page writes the header's "Generated" in the reader's zone from an ISO instant, and
     * the formatted text — the CI/CD JSON's generatedAt — stays in the generating JVM's zone. One
     * moment, two spellings: the instant is the same second the text names.
     */
    @Test
    void buildReportData_stampsTheGenerationInstantAsIsoBesideTheFormattedText() {
        engine.recordSample("Sampler1", 100, true, 500, 100, 1700000000000L, 5, 10);
        java.time.Instant before = java.time.Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MILLIS);
        TestMetadata meta = engine.buildReportData("test").getMetadata();
        java.time.Instant after = java.time.Instant.now();

        java.time.Instant iso = java.time.Instant.parse(meta.getReportGeneratedAtIso());
        assertFalse(iso.isBefore(before), "the instant is the build's");
        assertFalse(iso.isAfter(after), "the instant is the build's");
        assertEquals(0, iso.getNano() % 1_000_000, "millisecond precision, which every Date.parse takes");
        assertEquals(com.jmeterwebinsightreport.core.util.FormatUtil.formatTimestamp(iso), meta.getReportGeneratedAt(),
                "the formatted text names the same moment");
    }

    @Test
    void recordSample_detectsTransactionControllers() {
        long ts = 1700000000000L;
        // Real transaction relationships come from sample sub-results (recorded by the listener).
        engine.recordTransaction("TC", "TC-0");
        engine.recordTransaction("TC", "TC-1");
        recordChild("TC-0", 100, true, 500, 100, ts, 5, 10);
        recordChild("TC-1", 120, true, 600, 120, ts + 100, 5, 10);
        engine.recordSample("TC", 220, true, 1100, 220, ts + 200, 5, 10);

        ReportData data = engine.buildReportData("test");
        Map<String, List<String>> hierarchy = data.getTransactionHierarchy();
        assertTrue(hierarchy.containsKey("TC"));
        assertTrue(hierarchy.get("TC").contains("TC-0"));
        assertTrue(hierarchy.get("TC").contains("TC-1"));

        SamplerStatistics parent = findSampler(data, "TC");
        assertTrue(parent.isTransactionController());
        assertEquals("TC", findSampler(data, "TC-0").getParentSamplerName());
    }

    @Test
    void theSecondsTotalsCountTheTopLevelSamplersAsTheTilesDo() {
        // T1: P11's Σ Total throughput line added up to 450 requests while the tile said 50, and its
        // bytes line read twice the requests' bytes
        long ts = 1700000000000L;
        engine.recordTransaction("Checkout", "Cart", true);
        engine.recordTransaction("Checkout", "Pay", true);
        engine.recordSample("Checkout", 300, false, 900, 90, ts, 10, 280);
        recordChild("Cart", 100, true, 400, 40, ts, 5, 90);
        recordChild("Pay", 200, false, 500, 50, ts + 100, 5, 190);
        engine.recordSample("Home", 10, true, 100, 10, ts + 200, -1, -1);

        TimeSeriesBucket b = engine.getTimeSeries().get(0);
        assertEquals(2, b.getSampleCount(), "Checkout and Home; Cart and Pay are inside Checkout");
        assertEquals(155.0, b.getMeanResponseTime(), 1e-9);
        assertEquals(2.0, b.getThroughput(), 1e-9);
        assertEquals(50.0, b.getErrorRate(), 1e-9, "the failed transaction, once");
        TimeSeriesBucket.SamplerBucketData total = b.getTotal();
        assertEquals(1000.0, total.getReceivedBytes(), 1e-9, "a transaction's bytes are its requests'");
        assertEquals(300.0, total.getMax(), 1e-9);
        assertEquals(10.0, total.getConnectTime(), 1e-9, "a mean over the samples that have one");
        assertEquals(4, b.getPerSamplerData().size(), "every sampler keeps its own series");
        assertEquals(engine.buildReportData("t").getTopLevelSampleCount(), b.getSampleCount(),
                "the seconds add up to the Total Samples tile");
    }

    @Test
    void aNameRunOnItsOwnAndInsideATransactionKeepsItsOwnRunsInTheWholeRun() {
        // tails-conversation-flows, 2026-11: "Open the conversation" ran inside "Whole session" in some
        // sessions and on its own in the rest, failing only on its own; the whole run left every "Open"
        // out once one was nested (0 errors where JMeter counted 17). A listener in the plan receives
        // Whole (with Open inside), and Open when it runs alone
        long ts = 1700000000000L;
        engine.recordSample("Whole", 40, true, 300, 30, ts, ts + 40, 0, 0, 1, 0, true);
        engine.recordTransaction("Whole", "Open", true);
        recordChild("Open", 30, true, 300, 30, ts, 0, 0);
        engine.recordTransaction("Open", "Get", true);
        recordChild("Get", 30, true, 300, 30, ts, 5, 20);
        engine.recordSample("Open", 60, false, 300, 30, ts + 1000, ts + 1060, 0, 0, 1, 1, true);
        engine.recordError("Open", "404", "Number of samples in transaction : 1, number of failing samples : 1",
                null, ts + 1000, "TG 1-1", null, null, null, true);
        engine.recordTransaction("Open", "Get", true);
        recordChild("Get", 60, false, 300, 30, ts + 1000, 5, 50);
        engine.recordError("Get", "404", "Not Found", null, ts + 1000, "TG 1-1", null, null, null, false);

        ReportData data = engine.buildReportData("t");
        // An overall code=404 rule counts the whole run's failure once: Open's own, not the request
        // inside it (and not zero, which the names with no parent gave)
        long topLevel404s = data.getErrorSummaries().stream()
                .filter(s -> "404".equals(s.getResponseCode()))
                .mapToLong(ErrorSummary::getTopLevelOccurrenceCount).sum();
        assertEquals(1, topLevel404s);
        assertEquals(2, data.getTopLevelSampleCount(), "Whole, and Open on its own");
        assertEquals(1, data.getTopLevelErrorCount(), "Open's own failure");
        OverallMetrics overall = OverallMetrics.of(data);
        assertEquals(50.0, overall.getErrorRate(), 1e-9);
        assertEquals(50.0, overall.getMean(), 1e-9, "the mean of the two samples the listener received");
        assertEquals(40.0, overall.getMin(), 1e-9);
        assertEquals(60.0, overall.getMax(), 1e-9);
        assertEquals(60.0, data.getOverallP99(), 1e-9, "a percentile of those two samples");
        assertEquals(2, findSampler(data, "Open").getSampleCount(), "its row counts every run of the name");
        // It ran on its own, so it is a top-level row: shown, reached by blanket rules, a JUnit testcase.
        // Whole keeps its badge with no child under it; Open keeps its own request
        assertNull(findSampler(data, "Open").getParentSamplerName());
        assertTrue(findSampler(data, "Whole").isTransactionController());
        assertEquals(List.of(), data.getTransactionHierarchy().get("Whole"));
        assertEquals(List.of("Get"), data.getTransactionHierarchy().get("Open"));
        assertEquals("Open", findSampler(data, "Get").getParentSamplerName());
    }

    @Test
    void anApdexThresholdSetAfterTheFirstSampleKeepsTheWholeRun() {
        // Review finding (2026-11-05): the whole run was created again when T was set, so a T set after
        // sampling dropped every sample from every whole-run figure while the rows kept theirs
        engine.recordSample("A", 100, true, 10, 1, 1700000000000L, -1, -1);
        engine.setApdexThresholds(new ApdexThresholds(100, 400));
        assertEquals(1, engine.buildReportData("t").getTopLevelSampleCount());
    }

    @Test
    void aNameInsideTwoTransactionsIsPlacedUnderTheFirstByNameAndNamesTheOther() {
        // One row per name, so one parent: it was whichever the hash map visited last, and the page
        // listed the row under both. Now the first by name, every run, and the row names the other
        long ts = 1700000000000L;
        engine.recordSample("Whole B", 40, true, 300, 30, ts, ts + 40, 0, 0, 1, 0, true);
        engine.recordTransaction("Whole B", "Open", true);
        recordChild("Open", 30, true, 300, 30, ts, 0, 0);
        engine.recordSample("Whole A", 40, true, 300, 30, ts + 100, ts + 140, 0, 0, 1, 0, true);
        engine.recordTransaction("Whole A", "Open", true);
        recordChild("Open", 30, true, 300, 30, ts + 100, 0, 0);

        ReportData data = engine.buildReportData("t");
        assertEquals("Whole A", findSampler(data, "Open").getParentSamplerName());
        assertEquals(List.of("Open"), data.getTransactionHierarchy().get("Whole A"));
        assertEquals(List.of(), data.getTransactionHierarchy().get("Whole B"), "listed under one parent only");
        assertTrue(findSampler(data, "Whole B").isTransactionController());
        assertEquals(List.of("Whole B"), findSampler(data, "Open").getAlsoRunsInside());
    }

    @Test
    void aNameThatAlsoRunsOnItsOwnNamesTheTransactionsItRanInside() {
        long ts = 1700000000000L;
        engine.recordSample("Whole", 40, true, 300, 30, ts, ts + 40, 0, 0, 1, 0, true);
        engine.recordTransaction("Whole", "Open", true);
        recordChild("Open", 30, true, 300, 30, ts, 0, 0);
        engine.recordSample("Open", 30, true, 300, 30, ts + 1000, ts + 1030, 0, 0, 1, 0, true);

        ReportData data = engine.buildReportData("t");
        assertNull(findSampler(data, "Open").getParentSamplerName());
        assertEquals(List.of("Whole"), findSampler(data, "Open").getAlsoRunsInside());
        assertEquals(List.of(), findSampler(data, "Whole").getAlsoRunsInside());
    }

    @Test
    void aParentThatWouldCloseALoopIsNotTaken() {
        // X holds A holds B in one session, Y holds B holds A in another: by name A would go under B and
        // B under A, and no row of either would be reachable from the top
        long ts = 1700000000000L;
        engine.recordSample("X", 40, true, 300, 30, ts, ts + 40, 0, 0, 1, 0, true);
        engine.recordTransaction("X", "A", true);
        recordChild("A", 30, true, 300, 30, ts, 0, 0);
        engine.recordTransaction("A", "B", true);
        recordChild("B", 20, true, 300, 30, ts, 0, 0);
        engine.recordSample("Y", 40, true, 300, 30, ts + 100, ts + 140, 0, 0, 1, 0, true);
        engine.recordTransaction("Y", "B", true);
        recordChild("B", 30, true, 300, 30, ts + 100, 0, 0);
        engine.recordTransaction("B", "A", true);
        recordChild("A", 20, true, 300, 30, ts + 100, 0, 0);

        ReportData data = engine.buildReportData("t");
        assertEquals("B", findSampler(data, "A").getParentSamplerName(), "A's first parent by name");
        assertEquals("Y", findSampler(data, "B").getParentSamplerName(), "A would close a loop, so Y");
        assertEquals(List.of("X"), findSampler(data, "A").getAlsoRunsInside());
        assertEquals(List.of("A"), findSampler(data, "B").getAlsoRunsInside());
    }

    @Test
    void theSecondsTotalsCountANameThatAlsoRunsNestedInTheSecondsItRanOnItsOwn() {
        // The Σ Total lines pooled the seconds' names that were no child, so a second in which "Open"
        // ran on its own and failed drew no sample and 0% errors (tails: the Σ error line was 0 in all
        // 305 seconds)
        long ts = 1700000000000L;
        engine.recordSample("Whole", 40, true, 300, 30, ts, ts + 40, 0, 0, 1, 0, true);
        engine.recordTransaction("Whole", "Open", true);
        recordChild("Open", 30, true, 300, 30, ts, 0, 0);
        engine.recordSample("Open", 60, false, 300, 30, ts + 1000, ts + 1060, 0, 0, 1, 1, true);

        TimeSeriesBucket second = bucketAt(engine.getTimeSeries(), ts + 1000);
        assertEquals(1, second.getSampleCount(), "Open on its own");
        assertEquals(100.0, second.getErrorRate(), 1e-9);
        assertEquals(1, bucketAt(engine.getTimeSeries(), ts).getSampleCount(), "Whole; Open is inside it");
        long seconds = engine.getTimeSeries().stream().mapToLong(TimeSeriesBucket::getSampleCount).sum();
        assertEquals(engine.buildReportData("t").getTopLevelSampleCount(), seconds,
                "the seconds add up to the Total Samples tile");
    }

    @Test
    void aTransactionHoldingARequestOfItsOwnNameCountsOnceInTheWholeRun() {
        // S1: the run counted 60 samples where a listener in the plan received 40
        long ts = 1700000000000L;
        for (int i = 0; i < 2; i++) {
            boolean ok = i == 0;
            engine.recordSample("Login", 30, ok, 300, 30, ts + i * 1000, ts + i * 1000 + 30, 0, 0, 1, ok ? 0 : 1, true);
            engine.recordTransaction("Login", "Login", true);
            recordChild("Login", 30, ok, 300, 30, ts + i * 1000, 5, 20);
        }
        ReportData data = engine.buildReportData("t");
        assertEquals(2, data.getTopLevelSampleCount());
        assertEquals(1, data.getTopLevelErrorCount());
    }

    @Test
    void theSecondsTotalPercentileIsAPercentileOfItsSamplesNotAMeanOfTheSamplers() {
        long ts = 1700000000000L;
        for (int i = 0; i < 99; i++) {
            engine.recordSample("busy", 100, true, 0, 0, ts + i, -1, -1);
        }
        engine.recordSample("rare", 4000, true, 0, 0, ts + 500 - 4000, -1, -1);   // ends in the second (T7)

        TimeSeriesBucket.SamplerBucketData total = bucketAt(engine.getTimeSeries(), ts).getTotal();
        // The rank rule over the second's 100 samples: rank 95 is 100 ms. The page used to draw the
        // samplers' P95s weighted by count: (100 x 99 + 4000) / 100 = 139.
        assertEquals(100.0, total.getP95(), 1e-9);
        assertEquals(4000.0, total.getMax(), 1e-9);
    }

    @Test
    void theErrorsTabCountsFailedRequestsAsJMetersHtmlReportDoes() {
        // E3: pilot-D listed "Checkout Flow | 500 x69" beside the "Payment | 500 x69" that failed it
        String tx = "Number of samples in transaction : 2, number of failing samples : 1";
        long ts = 1700000000000L;
        engine.recordTransaction("Checkout", "Cart", true);
        engine.recordTransaction("Checkout", "Pay", true);
        engine.recordSample("Checkout", 300, false, 900, 90, ts, 0, 0);
        engine.recordTransactionRow(1);
        engine.recordError("Checkout", "500", tx, ts, "TG 1-1");
        recordChild("Cart", 100, true, 400, 40, ts, 5, 90);
        recordChild("Pay", 200, false, 500, 50, ts + 100, 5, 190);
        engine.recordError("Pay", "500", "Internal Server Error", ts + 100, "TG 1-1");
        engine.recordSample("Home", 10, false, 100, 10, ts + 200, 1, 9);
        engine.recordError("Home", "503", "Service Unavailable", ts + 200, "TG 1-2");

        ReportData data = engine.buildReportData("t");
        assertEquals(3, data.getRequestSampleCount(), "Cart, Pay, Home: the transaction's own result is not a request");
        List<ErrorSummary> requests = data.requestErrorSummaries();
        assertEquals(2, requests.size());
        assertEquals(2, data.requestErrorCount());
        for (ErrorSummary s : requests) {
            assertFalse(s.isTransactionRow());
            assertEquals(50.0, s.getPercentageOfErrors(), 1e-9);
            assertEquals(100.0 / 3, s.getPercentageOfAllSamples(), 1e-9);
        }
        assertEquals(3, data.getErrorSummaries().size(), "the asserts still read the transaction's failure");
        assertTrue(data.getErrorSummaries().stream().anyMatch(ErrorSummary::isTransactionRow));
        assertEquals(2, data.getErrorRecords().size(), "no detail record for the transaction's own result");
        assertEquals(2, data.getTopLevelErrorCount(), "the Error Rate tile counts the failed transaction and Home");
    }

    @Test
    void errorsAreGroupedPerSamplerByJMetersTypeOfError() {
        // E1: pilot-D "Payment | 500 x69" is JMeter's "500/Internal Server Error x44" and
        // "500/Database timeout x25"; its failed assertions on a 200 are their failure message
        long ts = 1700000000000L;
        for (int i = 0; i < 3; i++) {
            engine.recordError("Payment", "500", "Internal Server Error", null, ts + i, "TG 1-1", null, null, null);
        }
        engine.recordError("Payment", "500", "Database timeout", null, ts + 5, "TG 1-1", null, null, null);
        engine.recordError("Search", "200", "OK", "Test failed: text expected to contain /order-id/", ts + 6,
                "TG 1-1", null, null, null);
        engine.recordError("Search", "200", "OK", null, ts + 7, "TG 1-1", null, null, null);

        List<ErrorSummary> groups = engine.buildReportData("t").getErrorSummaries();
        assertEquals(4, groups.size());
        assertEquals(3, groups.stream().filter(g -> g.getErrorType().equals("500/Internal Server Error"))
                .findFirst().get().getOccurrenceCount());
        assertTrue(groups.stream().anyMatch(g -> g.getErrorType().equals("500/Database timeout")));
        ErrorSummary assertion = groups.stream()
                .filter(g -> g.getErrorType().startsWith("Test failed")).findFirst().get();
        assertEquals("Test failed: text expected to contain /order-id/", assertion.getFailureMessage());
        assertTrue(groups.stream().anyMatch(g -> g.getErrorType().equals("Assertion failed")));
        assertEquals("Test failed: text expected to contain /order-id/",
                engine.getErrorRecords().get(4).getErrorType(), "the record carries its type too");
    }

    @Test
    void theDetailRecordsAreTruncatedOnlyByFailedRequests() {
        String tx = "Number of samples in transaction : 1, number of failing samples : 1";
        for (int i = 0; i < 500; i++) {
            engine.recordSample("Flow", 10, false, 0, 0, 1700000000000L + i, -1, -1);
            engine.recordTransactionRow(1);
            engine.recordError("Flow", "500", tx, 1700000000000L + i, "TG 1-1");
            engine.recordSample("Pay", 10, false, 0, 0, 1700000000000L + i, -1, -1);
            engine.recordError("Pay", "500", "Internal Server Error", 1700000000000L + i, "TG 1-1");
        }
        assertFalse(engine.isErrorRecordsTruncated(), "500 failed requests, all kept");
        assertEquals(500, engine.getErrorRecords().size());
    }

    @Test
    void recordSample_noFalseTransactionFromNamePrefix() {
        long ts = 1700000000000L;
        // REST-style names share a prefix but are independent samplers — must NOT be nested (B8).
        engine.recordSample("GET /api/users", 100, true, 500, 100, ts, 5, 10);
        engine.recordSample("GET /api/users/{id}", 120, true, 600, 120, ts + 100, 5, 10);
        engine.recordSample("GET /api/users/{id}/orders", 130, true, 600, 120, ts + 200, 5, 10);

        ReportData data = engine.buildReportData("test");
        assertTrue(data.getTransactionHierarchy().isEmpty(),
                "name prefixes must not create a transaction hierarchy");
        for (SamplerStatistics s : data.getSamplerStatistics()) {
            assertNull(s.getParentSamplerName());
            assertFalse(s.isTransactionController());
        }
    }

    @Test
    void recordTransaction_subResultsThatAreNotTransactionsNestButAreNotBadged() {
        // "Retrieve all embedded resources", follow-redirect chains and retries all produce
        // sub-results. Nesting them is right — the parent's elapsed time already contains
        // them — but the parent is a plain HTTP sampler, not a Transaction Controller.
        long ts = 1700000000000L;
        engine.recordTransaction("Home", "https://cdn/app.css", false);
        engine.recordTransaction("Home", "https://cdn/app.js", false);
        engine.recordSample("Home", 400, true, 5000, 200, ts, 5, 10);
        recordChild("https://cdn/app.css", 50, true, 1000, 50, ts + 1, 5, 10);
        recordChild("https://cdn/app.js", 60, true, 2000, 50, ts + 2, 5, 10);

        ReportData data = engine.buildReportData("test");

        assertEquals(List.of("https://cdn/app.css", "https://cdn/app.js"),
                data.getTransactionHierarchy().get("Home"),
                "embedded resources still nest under their parent");
        assertEquals("Home", findSampler(data, "https://cdn/app.css").getParentSamplerName());
        assertFalse(findSampler(data, "Home").isTransactionController(),
                "a plain HTTP sampler must not be presented as a Transaction Controller");
    }

    @Test
    void recordTransaction_realTransactionControllersAreStillBadged() {
        long ts = 1700000000000L;
        engine.recordTransaction("Login Flow", "POST /login", true);
        engine.recordSample("Login Flow", 300, true, 100, 10, ts, 5, 10);
        recordChild("POST /login", 150, true, 50, 5, ts + 1, 5, 10);

        ReportData data = engine.buildReportData("test");

        assertTrue(findSampler(data, "Login Flow").isTransactionController());
    }

    @Test
    void recordTransaction_badgesOnlyTheRealControllerWhenBothArePresent() {
        long ts = 1700000000000L;
        engine.recordTransaction("Login Flow", "POST /login", true);
        engine.recordTransaction("Home", "https://cdn/app.css", false);
        engine.recordSample("Login Flow", 300, true, 100, 10, ts, 5, 10);
        recordChild("POST /login", 150, true, 50, 5, ts + 1, 5, 10);
        engine.recordSample("Home", 400, true, 100, 10, ts + 2, 5, 10);
        recordChild("https://cdn/app.css", 50, true, 50, 5, ts + 3, 5, 10);

        ReportData data = engine.buildReportData("test");

        assertTrue(findSampler(data, "Login Flow").isTransactionController());
        assertFalse(findSampler(data, "Home").isTransactionController());
        // Both still nest, so neither child is left at top level to be counted twice.
        long topLevel = data.getSamplerStatistics().stream()
                .filter(s -> s.getParentSamplerName() == null)
                .mapToLong(SamplerStatistics::getSampleCount)
                .sum();
        assertEquals(2, topLevel);
    }

    private static SamplerStatistics findSampler(ReportData data, String name) {
        return data.getSamplerStatistics().stream()
                .filter(s -> name.equals(s.getSamplerName()))
                .findFirst().orElse(null);
    }

    // ---- Audit-fix regression tests ----

    @Test
    void apdex_failuresAreFrustratedRegardlessOfSpeed() {
        // A4: fast but failing samples must NOT count as satisfied.
        long ts = 1700000000000L;
        for (int i = 0; i < 100; i++) {
            engine.recordSample("fast-fail", 40, false, 10, 10, ts + i, 1, 1);
        }
        SamplerStatistics s = findSampler(engine.buildReportData("t"), "fast-fail");
        assertEquals(0.0, s.getApdexScore(), 0.001, "all-fast-failures must score Apdex 0");
    }

    @Test
    void apdex_fastSuccessesAreSatisfied() {
        long ts = 1700000000000L;
        for (int i = 0; i < 100; i++) {
            engine.recordSample("fast-ok", 40, true, 10, 10, ts + i, 1, 1);
        }
        SamplerStatistics s = findSampler(engine.buildReportData("t"), "fast-ok");
        assertEquals(1.0, s.getApdexScore(), 0.001, "all-fast-successes must score Apdex 1");
    }

    @Test
    void errorSummaries_notCappedByDetailRecordLimit() {
        // A3: error summary counts/percentages must reflect ALL errors, not the 500 detail cap.
        long ts = 1700000000000L;
        int n = 1500;
        for (int i = 0; i < n; i++) {
            engine.recordSample("api", 50, false, 10, 10, ts + i, 1, 1);
            engine.recordError("api", "500", "err", ts + i, "t", null, null, null);
        }
        ReportData data = engine.buildReportData("t");
        long summed = data.getErrorSummaries().stream()
                .mapToLong(ErrorSummary::getOccurrenceCount).sum();
        assertEquals(n, summed, "summary count must equal total errors, not the detail cap");
        double pct = data.getErrorSummaries().stream()
                .mapToDouble(ErrorSummary::getPercentageOfErrors).sum();
        assertEquals(100.0, pct, 0.01, "percentage-of-errors must sum to ~100%");
        assertTrue(data.getErrorRecords().size() <= 500, "detailed records stay capped");
        assertTrue(data.isErrorRecordsTruncated(), "truncation flag set when errors exceed cap");
    }

    @Test
    void overallPercentiles_areTrueMergedPercentile() {
        // B11: overall p95 is the percentile of the merged distribution, not an average.
        long ts = 1700000000000L;
        // Sampler A: uniformly 100ms; Sampler B: uniformly 1000ms; equal counts.
        for (int i = 0; i < 500; i++) {
            engine.recordSample("A", 100, true, 10, 10, ts + i, 1, 1);
            engine.recordSample("B", 1000, true, 10, 10, ts + i, 1, 1);
        }
        ReportData data = engine.buildReportData("t");
        // Merged distribution is half 100 / half 1000; p95 must be up in the 1000 band,
        // far above the average of the two per-sampler p95s (~550).
        assertTrue(data.getOverallP95() > 900,
                "overall p95 should reflect the merged tail, got " + data.getOverallP95());
    }

    @Test
    void recordSample_hidesUtilitySamplers() {
        long ts = 1700000000000L;
        engine.recordSample("JSR223 Sampler", 10, true, 100, 50, ts, 1, 2);
        engine.recordSample("Debug Sampler", 5, true, 50, 25, ts + 100, 1, 2);
        engine.recordSample("HTTP Request", 100, true, 500, 100, ts + 200, 5, 10);

        ReportData data = engine.buildReportData("test");
        List<String> hidden = data.getHiddenSamplers();
        assertTrue(hidden.contains("JSR223 Sampler"));
        assertTrue(hidden.contains("Debug Sampler"));
        assertFalse(hidden.contains("HTTP Request"));
    }

    @Test
    void recordSample_limitsErrorRecords() {
        long ts = 1700000000000L;
        for (int i = 0; i < 600; i++) {
            engine.recordError("Sampler1", "500", "Error", ts + i, "Thread-1",
                    null, null, null);
        }

        List<ErrorRecord> errors = engine.getErrorRecords();
        assertEquals(500, errors.size());
    }

    @Test
    void recordSample_truncatesErrorResponseBody() {
        long ts = 1700000000000L;
        // DEFAULT_MAX_BODY_LENGTH = 16384 (16KB)
        StringBuilder longBody = new StringBuilder();
        for (int i = 0; i < 20000; i++) {
            longBody.append('x');
        }

        engine.recordError("Sampler1", "500", "Error", ts, "Thread-1",
                null, null, longBody.toString());

        List<ErrorRecord> errors = engine.getErrorRecords();
        assertEquals(1, errors.size());
        assertEquals(16384 + 3, errors.get(0).getResponseBody().length());
        assertTrue(errors.get(0).getResponseBody().endsWith("..."));
    }

    @Test
    void recordError_capturesResponseCodeAndMessage() {
        long ts = 1700000000000L;
        engine.recordError("LoginAPI", "503", "Service Unavailable", ts, "Thread-1",
                "http://example.com/login", null, null);

        List<ErrorRecord> errors = engine.getErrorRecords();
        assertEquals(1, errors.size());
        ErrorRecord err = errors.get(0);
        assertEquals("LoginAPI", err.getSamplerName());
        assertEquals("503", err.getResponseCode());
        assertEquals("Service Unavailable", err.getResponseMessage());
        assertEquals("Thread-1", err.getThreadName());
        assertEquals("http://example.com/login", err.getRequestUrl());
    }

    @Test
    void buildReportData_returnsCompleteData() {
        long ts = 1700000000000L;
        engine.recordSample("Sampler1", 100, true, 500, 100, ts, 5, 10);
        engine.recordSample("Sampler1", 200, false, 500, 100, ts + 1000, 5, 10);
        engine.recordError("Sampler1", "500", "Internal Error", ts + 1000, "Thread-1",
                null, null, null);

        ReportData data = engine.buildReportData("MyTest");

        assertNotNull(data.getMetadata());
        assertNotNull(data.getSamplerStatistics());
        assertNotNull(data.getTimeSeries());
        assertNotNull(data.getErrorRecords());
        assertNotNull(data.getErrorSummaries());
        assertNotNull(data.getHiddenSamplers());
        assertNotNull(data.getTransactionHierarchy());
        assertFalse(data.getSamplerStatistics().isEmpty());
        assertFalse(data.getTimeSeries().isEmpty());
        assertFalse(data.getErrorRecords().isEmpty());
    }

    @Test
    void buildReportData_calculatesTestMetadata() {
        long ts = 1700000000000L;
        engine.recordSample("Sampler1", 100, true, 500, 100, ts, 5, 10);
        engine.recordSample("Sampler1", 200, false, 500, 100, ts + 5000, 5, 10);

        ReportData data = engine.buildReportData("MyTest");

        TestMetadata meta = data.getMetadata();
        assertEquals("MyTest", meta.getTestName());
        // The window ends when the LAST SAMPLE ENDS, not when it started: the second sample
        // starts at +5000 ms and takes 200 ms. Per-sampler throughput uses the same window,
        // so the duration the total-throughput tile divides by has to agree with it.
        assertEquals(5200, meta.getDurationMillis());
        assertEquals(meta.getDurationMillis(),
                meta.getEndTime().toEpochMilli() - meta.getStartTime().toEpochMilli(),
                "endTime - startTime must equal durationMillis");
        assertEquals(2, meta.getTotalSamples());
        assertEquals(1, meta.getTotalErrors());
        assertNotNull(meta.getStartTime());
        assertNotNull(meta.getEndTime());
    }

    @Test
    void buildReportData_calculatesThroughput() {
        long ts = 1700000000000L;
        // 10 samples over 5 seconds = 2.0 req/sec
        for (int i = 0; i < 10; i++) {
            engine.recordSample("Sampler1", 100, true, 500, 100, ts + i * 555, 5, 10);
        }

        ReportData data = engine.buildReportData("ThroughputTest");
        SamplerStatistics stat = data.getSamplerStatistics().get(0);
        assertTrue(stat.getThroughput() > 0, "Throughput should be positive");
    }

    @Test
    void threadSafety_concurrentRecording() throws InterruptedException {
        int threadCount = 10;
        int samplesPerThread = 100;
        ExecutorService executor = Executors.newFixedThreadPool(threadCount);
        CountDownLatch latch = new CountDownLatch(threadCount);

        long ts = 1700000000000L;
        for (int t = 0; t < threadCount; t++) {
            final int threadNum = t;
            executor.submit(() -> {
                try {
                    for (int i = 0; i < samplesPerThread; i++) {
                        engine.recordSample("ConcurrentSampler", 100 + i, true, 500, 100,
                                ts + threadNum * 1000 + i, 5, 10);
                    }
                } finally {
                    latch.countDown();
                }
            });
        }

        assertTrue(latch.await(10, TimeUnit.SECONDS), "Timed out waiting for threads");
        executor.shutdown();

        ReportData data = engine.buildReportData("ConcurrencyTest");
        assertEquals(threadCount * samplesPerThread,
                data.getMetadata().getTotalSamples());
    }

    @Test
    void reset_clearsAllData() {
        long ts = 1700000000000L;
        engine.recordSample("Sampler1", 100, true, 500, 100, ts, 5, 10);
        engine.recordSample("Sampler1", 200, false, 500, 100, ts + 1000, 5, 10);
        engine.recordError("Sampler1", "500", "Error", ts + 1000, "Thread-1",
                null, null, null);

        // Verify data exists
        assertFalse(engine.getStatisticsSnapshot().isEmpty());
        assertFalse(engine.getTimeSeries().isEmpty());
        assertFalse(engine.getErrorRecords().isEmpty());

        // Reset
        engine.reset();

        // Verify all cleared
        assertTrue(engine.getStatisticsSnapshot().isEmpty());
        assertTrue(engine.getTimeSeries().isEmpty());
        assertTrue(engine.getErrorRecords().isEmpty());

        ReportData data = engine.buildReportData("AfterReset");
        assertEquals(0, data.getMetadata().getTotalSamples());
        assertEquals(0, data.getMetadata().getTotalErrors());
    }

    // --- Apdex threshold boundary (CORE-2) ---

    @Test
    void apdex_samplesExactlyAtThresholdAreSatisfied() {
        // Apdex defines satisfied as t <= T. A t-digest CDF interpolates, so mass sitting
        // exactly on T contributed only half a sample and this scored 0.75 instead of 1.00.
        // Constant-time mocked services and coarse timers land on T routinely.
        long ts = 1700000000000L;
        for (int i = 0; i < 100; i++) {
            engine.recordSample("exactly-at-T", 500, true, 10, 10, ts + i, 1, 1);
        }

        SamplerStatistics s = findSampler(engine.buildReportData("t"), "exactly-at-T");
        assertEquals(1.0, s.getApdexScore(), 0.001,
                "every sample is at exactly the 500 ms threshold, so Apdex must be 1.00");
    }

    @Test
    void apdex_singleSampleExactlyAtThresholdIsSatisfied() {
        long ts = 1700000000000L;
        engine.recordSample("one-at-T", 500, true, 10, 10, ts, 1, 1);

        SamplerStatistics s = findSampler(engine.buildReportData("t"), "one-at-T");
        assertEquals(1.0, s.getApdexScore(), 0.001);
    }

    @Test
    void apdex_samplesExactlyAtFAreTolerating() {
        // F, 1500 ms, is the tolerating/frustrated boundary, and is inclusive on the same rule.
        long ts = 1700000000000L;
        for (int i = 0; i < 100; i++) {
            engine.recordSample("at-F", 1500, true, 10, 10, ts + i, 1, 1);
        }

        SamplerStatistics s = findSampler(engine.buildReportData("t"), "at-F");
        assertEquals(0.5, s.getApdexScore(), 0.001, "all tolerating scores 0.5");
    }

    @Test
    void apdex_justOverThresholdIsTolerating() {
        long ts = 1700000000000L;
        for (int i = 0; i < 100; i++) {
            engine.recordSample("just-over-T", 501, true, 10, 10, ts + i, 1, 1);
        }

        SamplerStatistics s = findSampler(engine.buildReportData("t"), "just-over-T");
        assertEquals(0.5, s.getApdexScore(), 0.001);
    }

    @Test
    void apdex_justOverFIsFrustrated() {
        // JMeter's F and not 4 x T: 1501 ms is frustrated in JMeter's report, where 4 x 500 took it as tolerating
        long ts = 1700000000000L;
        for (int i = 0; i < 100; i++) {
            engine.recordSample("just-over-F", 1501, true, 10, 10, ts + i, 1, 1);
        }

        SamplerStatistics s = findSampler(engine.buildReportData("t"), "just-over-F");
        assertEquals(0.0, s.getApdexScore(), 0.001);
    }

    @Test
    void apdex_honoursCustomThresholds() {
        engine.setApdexThresholds(new ApdexThresholds(1000, 1200));
        long ts = 1700000000000L;
        for (int i = 0; i < 100; i++) {
            engine.recordSample("custom-T", 1000, true, 10, 10, ts + i, 1, 1);
        }

        engine.recordSample("custom-F", 1200, true, 10, 10, ts, 1, 1);
        engine.recordSample("custom-F", 1201, true, 10, 10, ts, 1, 1);

        ReportData data = engine.buildReportData("t");
        assertEquals(1.0, findSampler(data, "custom-T").getApdexScore(), 0.001, "1000 ms is satisfied when T = 1000");
        assertEquals(0.25, findSampler(data, "custom-F").getApdexScore(), 0.001, "one tolerating, one frustrated");
    }

    @Test
    void apdex_leavesOutATransactionWithNothingInsideItAsJMetersReportDoes() {
        // JMeter's ApdexSummaryConsumer skips a row whose message begins "Number of samples in transaction : 0". The
        // row is still a sample, as the Aggregate Report counts it: 3 samples, of which the score is over 2
        long ts = 1700000000000L;
        String[] messages = {"Number of samples in transaction : 0, number of failing samples : 0",
                "Number of samples in transaction : 2, number of failing samples : 0",
                "Number of samples in transaction : 10, number of failing samples : 0"};
        for (int i = 0; i < messages.length; i++) {
            RunSample s = new RunSample();
            s.kind = RunSample.Kind.TRANSACTION;
            s.name = "Checkout";
            s.message = messages[i];
            s.start = ts + i * 1000L;
            s.elapsed = i == 0 ? 0L : 1000L;
            s.success = true;
            SampleFeed.feed(engine, s, null);
            if (i == 0) {
                s.name = "Always skipped";
                SampleFeed.feed(engine, s, null);
                OverallMetrics none = OverallMetrics.of(engine.buildReportData("t"));
                assertEquals(2, none.getTotalSamples());
                assertTrue(Double.isNaN(none.getApdex()), "a run of nothing else has no score");
            }
        }
        ReportData data = engine.buildReportData("t");
        assertEquals(3, findSampler(data, "Checkout").getSampleCount());
        assertEquals(0.5, findSampler(data, "Checkout").getApdexScore(), 1e-9, "both of the two that count tolerating");
        assertTrue(Double.isNaN(findSampler(data, "Always skipped").getApdexScore()), "JMeter gives it no row");
        assertEquals(4, OverallMetrics.of(data).getTotalSamples());
        assertEquals(0.5, OverallMetrics.of(data).getApdex(), 1e-9);
    }

    @Test
    void anAggregatedResultCountsAsTheSamplesItStandsFor() {
        // B6: JMeter's Statistical mode sends one result for 10 samples, 1,000 ms in all, 3 failed.
        // JMeter's Aggregate Report counts 10 samples of 100 ms (StatCalculator.addValue(1000, 10)).
        long ts = 1700000000000L;
        engine.recordSample("S", 1000, false, 5000, 500, ts, ts + 1000, -1, -1, 10, 3);
        engine.recordSample("S", 40, true, 500, 50, ts + 1000, ts + 1040, -1, -1, 1, 0);

        ReportData data = engine.buildReportData("t");
        SamplerStatistics s = findSampler(data, "S");
        assertEquals(11, s.getSampleCount());
        assertEquals(3, s.getErrorCount());
        assertEquals(1040 / 11.0, s.getMeanResponseTime(), 1e-9);
        assertEquals(40, s.getMinResponseTime(), 0.0);
        assertEquals(100, s.getMaxResponseTime(), 0.0, "each of the 10 took 100 ms");
        assertEquals(100, s.getMedianResponseTime(), 0.0);
        assertEquals(5500, s.getTotalReceivedBytes(), 0.0, "bytes once per result");
        assertEquals(11, data.getMetadata().getTotalSamples());
        assertEquals(3, data.getMetadata().getTotalErrors());
        assertEquals(11, data.getTimeSeries().get(0).getSampleCount() + data.getTimeSeries().get(1).getSampleCount());
    }

    @Test
    void aBusySecondsPercentilesAndHistogramCountEverySample() {
        // T6: 300 requests in one second of one sampler. The second used to keep a random 128 of
        // them, so its percentiles and heatmap cells moved between two builds of one file. Now
        // they are the Samplers table's rule over all 300, and the bins are true counts.
        long ts = 1700000000000L;
        LiveStatisticsEngine again = new LiveStatisticsEngine();
        for (int i = 0; i < 300; i++) {
            long rt = i < 200 ? 10 + i % 40 : (i < 297 ? 300 + i : 6000);   // 200 fast, 97 at 500-596, 3 at 6 s
            // each ends inside the second, where its figures go (T7)
            engine.recordSample("Busy", rt, true, 10, 10, ts + i - rt, 1, 1);
            again.recordSample("Busy", rt, true, 10, 10, ts + 299 - i - rt, 1, 1);
        }

        TimeSeriesBucket.SamplerBucketData second =
                bucketAt(engine.buildReportData("t").getTimeSeries(), ts).getPerSamplerData().get("Busy");
        assertEquals(39, second.getP50(), 0.0);    // rank 150 of 300: the 30th fast value, 10 + 29
        assertEquals(569, second.getP90(), 0.0);   // rank round(300 * 0.9f) = 270: 300 + 269
        assertEquals(584, second.getP95(), 0.0);   // rank 285: 300 + 284
        assertEquals(596, second.getP99(), 0.0);   // rank round(297.0000029) = 297: the last before the 6 s ones
        assertArrayEquals(new int[]{200, 0, 0, 0, 97, 0, 0, 3}, second.getHistogramBins());

        TimeSeriesBucket.SamplerBucketData other =
                bucketAt(again.buildReportData("t").getTimeSeries(), ts).getPerSamplerData().get("Busy");
        assertEquals(second.getP90(), other.getP90(), 0.0, "fed in another order, the same second");
        assertArrayEquals(second.getHistogramBins(), other.getHistogramBins());
    }

    @Test
    void errorSummariesSpanEveryErrorPastTheKeptRecords() {
        // E2: 800 errors of one sampler and code, 1 s apart. The detail records stop at 500; the
        // summary's count, first and last cover all 800, so the grouped view can say so.
        long ts = 1700000000000L;
        for (int i = 0; i < 800; i++) {
            engine.recordSample("Pay", 10, false, 10, 10, ts + i * 1000L, 1, 1);
            engine.recordError("Pay", "500", "Internal", ts + i * 1000L, "T 1-1");
        }
        ReportData data = engine.buildReportData("t");
        assertEquals(500, data.getErrorRecords().size());
        ErrorSummary s = data.getErrorSummaries().get(0);
        assertEquals(800, s.getOccurrenceCount());
        assertEquals(ts, s.getFirstTimestamp());
        assertEquals(ts + 799_000L, s.getLastTimestamp());
    }

    @Test
    void errorRecordsAreListedByStartThenSamplerThenThread() {
        // E4: records arrive as samples finish, which the listener and the results file do not see in
        // one order. Listed by start, then sampler, then thread, two builds of one run read alike.
        long ts = 1700000000000L;
        engine.recordError("B", "500", "x", ts + 5, "T 1-2");
        engine.recordError("B", "500", "x", ts + 5, "T 1-1");
        engine.recordError("A", "500", "x", ts + 5, "T 1-9");
        engine.recordError("C", "503", "y", ts, "T 1-3");

        List<String> order = new java.util.ArrayList<>();
        for (ErrorRecord r : engine.getErrorRecords()) {
            order.add(r.getSamplerName() + "/" + r.getThreadName());
        }
        assertEquals(List.of("C/T 1-3", "A/T 1-9", "B/T 1-1", "B/T 1-2"), order);
    }

    @Test
    void aSampleThatEndsAfterItsElapsedTimeIsWindowedToItsEnd() {
        // B7: a Transaction Controller's parent sample with "include timers" off. Its elapsed time is
        // its children's 200 ms; it really ran 1 s, the rest think time. Two of them back to back
        // ran 2 s, so 1/s, where windowing to start + elapsed read 2 over 1.2 s.
        long ts = 1700000000000L;
        engine.recordSample("Checkout", 200, true, 10, 10, ts, ts + 1000, -1, -1);
        engine.recordSample("Checkout", 200, true, 10, 10, ts + 1000, ts + 2000, -1, -1);

        ReportData data = engine.buildReportData("t");
        assertEquals(1.0, findSampler(data, "Checkout").getThroughput(), 1e-9);
        assertEquals(2000, data.getMetadata().getDurationMillis());
        assertEquals(200.0, findSampler(data, "Checkout").getMeanResponseTime(), 1e-9, "the elapsed time is untouched");
    }

    @Test
    void apdex_wholeRunCountsWhatRanInsideASampleAndNothingElseOfTheRunDoes() {
        // JMeter's HTML report counts every row of the results file: a transaction's steps as well as the transaction.
        // Its Aggregate Report counts the transaction once, and the run's other figures follow that one
        long ts = 1700000000000L;
        engine.recordSample("Checkout", 1000, true, 300, 30, ts, ts + 1000, 0, 0, 1, 0, true);
        recordChild("Cart", 200, true, 100, 10, ts, 0, 0);
        recordChild("Pay", 9000, false, 200, 20, ts, 0, 0);
        engine.recordSample("Skipped", 0, true, 0, 0, ts, ts, 0, 0, 1, 0, false, false);   // empty, inside another

        ReportData data = engine.buildReportData("t");
        SamplerStatistics run = data.getWholeRun();
        assertEquals(3, run.getApdexSampleCount(), "the transaction, Cart and Pay");
        assertEquals(0.5, OverallMetrics.of(data).getApdex(), 1e-9, "(1 + 1 / 2 + 0) / 3");
        assertEquals(1, run.getSampleCount());
        assertEquals(0, run.getErrorCount());
        assertEquals(1000, run.getMeanResponseTime(), 1e-9);
        assertEquals(1000, run.getMinResponseTime(), 1e-9);
        assertEquals(1000, run.getMaxResponseTime(), 1e-9);
        assertEquals(300, run.getTotalReceivedBytes(), 1e-9);
        assertEquals(1000, data.getOverallMedian(), 1e-9);
        assertEquals(1000, data.getOverallP99(), 1e-9);
    }

    @Test
    void apdex_wholeRunIsComputedFromTheCountsAndRoundedOnce() {
        // "slow": 3 frustrated, scores 0.000. "mixed": 2 satisfied + 1 frustrated, 0.6667, shown
        // as 0.667. The mean of the shown scores is (0 * 3 + 0.667 * 3) / 6 = 0.3335, which a second
        // rounding makes 0.334; the run's own counts give 2 / 6 = 0.3333, 0.333 (B4, pilot-C 0.90 vs
        // 0.906). Three decimals, as JMeter's HTML report writes an Apdex.
        long ts = 1700000000000L;
        for (int i = 0; i < 3; i++) {
            engine.recordSample("slow", 5000, true, 10, 10, ts + i, 1, 1);
        }
        engine.recordSample("mixed", 100, true, 10, 10, ts, 1, 1);
        engine.recordSample("mixed", 100, true, 10, 10, ts + 1, 1, 1);
        engine.recordSample("mixed", 5000, true, 10, 10, ts + 2, 1, 1);

        ReportData data = engine.buildReportData("t");
        assertEquals(0.0, findSampler(data, "slow").getApdexScore(), 1e-9);
        assertEquals(0.667, findSampler(data, "mixed").getApdexScore(), 1e-9);
        assertEquals(2.0, findSampler(data, "mixed").getApdexSatisfied(), 1e-9);
        assertEquals(0.0, findSampler(data, "mixed").getApdexTolerating(), 1e-9);
        assertEquals(0.333, OverallMetrics.of(data).getApdex(), 1e-9);
    }

    @Test
    void apdex_mixedBucketsScoreProportionally() {
        long ts = 1700000000000L;
        // 50 satisfied (at T), 50 tolerating (at F) → (50 + 25) / 100 = 0.75
        for (int i = 0; i < 50; i++) {
            engine.recordSample("mixed", 500, true, 10, 10, ts + i, 1, 1);
        }
        for (int i = 50; i < 100; i++) {
            engine.recordSample("mixed", 1500, true, 10, 10, ts + i, 1, 1);
        }

        SamplerStatistics s = findSampler(engine.buildReportData("t"), "mixed");
        assertEquals(0.75, s.getApdexScore(), 0.001);
    }

    @Test
    void apdexThresholds_defaultsAreJMeters() {
        assertEquals(new ApdexThresholds(500, 1500), engine.getApdexThresholds());
    }

    @Test
    void apdexThresholds_setAndGet() {
        engine.setApdexThresholds(new ApdexThresholds(1000, 2500));
        assertEquals(1000, engine.getApdexThresholds().satisfied());
        assertEquals(2500, engine.getApdexThresholds().tolerated());
        assertEquals(2500, engine.buildReportData("t").getApdexToleratedThreshold());
    }

    @Test
    void buildReportData_includesApdexScore() {
        long ts = 1700000000000L;
        // Record samples with response times well under the default 500ms threshold
        // so apdex should be high (close to 1.0)
        for (int i = 0; i < 50; i++) {
            engine.recordSample("FastAPI", 100 + i, true, 500, 100,
                    ts + i * 100, 5, 10);
        }

        ReportData data = engine.buildReportData("ApdexTest");
        SamplerStatistics stat = data.getSamplerStatistics().get(0);

        assertTrue(stat.getApdexScore() > 0,
                "Apdex score should be positive for samples well under threshold");
    }

    @Test
    void maxResponseBodyLength_setAndGet() {
        long ts = 1700000000000L;
        engine.setMaxResponseBodyLength(8192);

        // Create a 10000-character response body
        StringBuilder longBody = new StringBuilder();
        for (int i = 0; i < 10000; i++) {
            longBody.append('x');
        }

        engine.recordError("Sampler1", "500", "Error", ts, "Thread-1",
                null, null, longBody.toString());

        List<ErrorRecord> errors = engine.getErrorRecords();
        assertEquals(1, errors.size());
        // Body should be truncated to 8192 + "..." (3 chars)
        assertEquals(8192 + 3, errors.get(0).getResponseBody().length());
        assertTrue(errors.get(0).getResponseBody().endsWith("..."));
    }


    // --- Thread safety of transaction registration (CORE-1) ---

    @Test
    void recordTransaction_concurrentRegistrationKeepsEveryChild() throws Exception {
        // Every sampler thread finishing the same Transaction Controller registers a child
        // on the same set. An unsynchronized HashMap resize under that load silently drops
        // registrations, leaving children unmarked and double-counted in tiles/percentiles.
        final int threads = 32;
        final int childrenPerThread = 40;
        final int expectedChildren = threads * childrenPerThread;

        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);

        for (int t = 0; t < threads; t++) {
            final int threadNo = t;
            pool.submit(() -> {
                try {
                    start.await();
                    for (int i = 0; i < childrenPerThread; i++) {
                        engine.recordTransaction("Login Flow", "child-" + threadNo + "-" + i);
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    done.countDown();
                }
            });
        }

        start.countDown();
        assertTrue(done.await(30, TimeUnit.SECONDS), "workers did not finish");
        pool.shutdown();

        // Every child must also exist as a sampler to appear in the hierarchy.
        long ts = 1700000000000L;
        engine.recordSample("Login Flow", 500, true, 1000, 200, ts, 5, 10);
        for (int t = 0; t < threads; t++) {
            for (int i = 0; i < childrenPerThread; i++) {
                recordChild("child-" + t + "-" + i, 10, true, 100, 10, ts + 1, 5, 10);
            }
        }

        ReportData data = engine.buildReportData("test");
        List<String> children = data.getTransactionHierarchy().get("Login Flow");
        assertNotNull(children, "parent must be recognised as a transaction controller");
        assertEquals(expectedChildren, children.size(),
                "no child registration may be lost under concurrency");
        assertEquals(expectedChildren, new java.util.HashSet<>(children).size(),
                "children must be unique");
    }

    @Test
    void recordTransaction_preservesRegistrationOrder() {
        engine.recordTransaction("TC", "third");
        engine.recordTransaction("TC", "first");
        engine.recordTransaction("TC", "second");
        engine.recordTransaction("TC", "first"); // duplicate must not reorder

        long ts = 1700000000000L;
        engine.recordSample("TC", 100, true, 100, 10, ts, 1, 1);
        recordChild("third", 10, true, 10, 1, ts, 1, 1);
        recordChild("first", 10, true, 10, 1, ts, 1, 1);
        recordChild("second", 10, true, 10, 1, ts, 1, 1);

        ReportData data = engine.buildReportData("test");
        assertEquals(java.util.Arrays.asList("third", "first", "second"),
                data.getTransactionHierarchy().get("TC"));
    }

    // --- Configuration validation (LIST-12) ---

    @Test
    void setMaxResponseBodyLength_rejectsNegative() {
        // A negative limit made the truncating substring in recordError throw for every
        // failed sample; JMeter swallows listener exceptions per event, so error details
        // vanished while the run still looked healthy.
        assertThrows(IllegalArgumentException.class, () -> engine.setMaxResponseBodyLength(-1));

        long ts = 1700000000000L;
        engine.recordError("Sampler1", "500", "Error", ts, "Thread-1", null, null, "body");
        assertEquals(1, engine.getErrorRecords().size(), "default limit still in effect");
    }

    @Test
    void setMaxResponseBodyLength_zeroIsAllowed() {
        engine.setMaxResponseBodyLength(0);

        long ts = 1700000000000L;
        engine.recordError("Sampler1", "500", "Error", ts, "Thread-1", null, null, "body");

        List<ErrorRecord> errors = engine.getErrorRecords();
        assertEquals(1, errors.size());
        assertEquals("...", errors.get(0).getResponseBody());
    }

    // --- Error-percentage population (CORE-9) ---

    @Test
    void errorSummaryPercentages_useThePopulationTheRowsAreDrawnFrom() {
        long ts = 1700000000000L;
        // A transaction controller with two children: 100 parent samples wrapping
        // 100 + 100 child samples. Only the 100 parent samples are top-level.
        engine.recordTransaction("Login Flow", "POST /login");
        engine.recordTransaction("Login Flow", "GET /profile");
        for (int i = 0; i < 100; i++) {
            boolean ok = i >= 10; // 10 failures
            engine.recordSample("Login Flow", 300, ok, 100, 10, ts + i, 1, 1);
            recordChild("POST /login", 150, true, 50, 5, ts + i, 1, 1);
            recordChild("GET /profile", 150, true, 50, 5, ts + i, 1, 1);
            if (!ok) {
                engine.recordError("Login Flow", "500", "Server Error", ts + i, "Thread-1");
            }
        }

        ReportData data = engine.buildReportData("test");

        // The tiles and cicd.json use the top-level population...
        assertEquals(100, data.getTopLevelSampleCount(), "only the TC parent is top-level");
        assertEquals(10, data.getTopLevelErrorCount());
        assertEquals(300, data.getMetadata().getTotalSamples(), "metadata counts every sample");

        // ...but the error rows include transaction children, so their percentage must divide
        // by the population those rows come from. Mixing a child-inclusive numerator with a
        // child-free denominator can push a row past 100% and makes rows disagree with their
        // own total.
        List<ErrorSummary> summaries = data.getErrorSummaries();
        assertEquals(1, summaries.size());
        assertEquals(10.0 / 300.0 * 100.0, summaries.get(0).getPercentageOfAllSamples(), 0.001);
        assertEquals(100.0, summaries.get(0).getPercentageOfErrors(), 0.001);
    }

    @Test
    void errorSummaryPercentages_neverExceedOneHundredPercent() {
        // A transaction controller whose child runs three times per iteration: 50 parent
        // samples, 150 child samples, all failing. The child's 150 errors measured against a
        // top-level population of 50 reads 300% — a child-inclusive numerator over a
        // child-free denominator.
        long ts = 1700000000000L;
        engine.recordTransaction("Login Flow", "POST /login");
        for (int i = 0; i < 50; i++) {
            engine.recordSample("Login Flow", 300, false, 100, 10, ts + i, 1, 1);
            engine.recordError("Login Flow", "500", "Server Error", ts + i, "T1");
            for (int c = 0; c < 3; c++) {
                recordChild("POST /login", 50, false, 50, 5, ts + i, 1, 1);
                engine.recordError("POST /login", "500", "Server Error", ts + i, "T1");
            }
        }

        ReportData data = engine.buildReportData("test");
        assertEquals(50, data.getTopLevelSampleCount());
        assertEquals(200, data.getMetadata().getTotalSamples());

        long summed = 0;
        for (ErrorSummary s : data.getErrorSummaries()) {
            assertTrue(s.getPercentageOfAllSamples() <= 100.0,
                    s.getSamplerName() + " reports " + s.getPercentageOfAllSamples()
                            + "% of all samples");
            summed += s.getOccurrenceCount();
        }
        assertEquals(data.getMetadata().getTotalErrors(), summed,
                "the error rows must sum to the error count they are shown against");
    }

    @Test
    void topLevelCounts_matchTotalsWhenThereIsNoHierarchy() {
        long ts = 1700000000000L;
        for (int i = 0; i < 20; i++) {
            engine.recordSample("GET /api/users", 100, i < 18, 100, 10, ts + i, 1, 1);
        }

        ReportData data = engine.buildReportData("test");

        assertEquals(20, data.getTopLevelSampleCount());
        assertEquals(2, data.getTopLevelErrorCount());
        assertEquals(data.getMetadata().getTotalSamples(), data.getTopLevelSampleCount());
    }

    // --- Per-sampler throughput window (CORE-10) ---

    @Test
    void throughput_windowRunsToTheEndOfTheLastSample() {
        long ts = 1700000000000L;
        // Two samples: starts 1000 ms apart, the second takes 200 ms.
        engine.recordSample("GET /api", 100, true, 0, 0, ts, -1, -1);
        engine.recordSample("GET /api", 200, true, 0, 0, ts + 1000, -1, -1);

        SamplerStatistics s = findSampler(engine.buildReportData("t"), "GET /api");
        // Window is 1200 ms, not 1000 ms — the last sample's elapsed time counts.
        assertEquals(2 / 1.2, s.getThroughput(), 0.0001);
    }

    @Test
    void throughput_singleSampleUsesItsOwnDuration() {
        long ts = 1700000000000L;
        // One 200 ms request. The old code hit a zero-length window and reported
        // "sampleCount per second" — 1/s — regardless of how long the request took.
        engine.recordSample("GET /slow", 200, true, 0, 0, ts, -1, -1);

        SamplerStatistics s = findSampler(engine.buildReportData("t"), "GET /slow");
        assertEquals(5.0, s.getThroughput(), 0.0001);
    }

    @Test
    void throughput_bytesRatesUseTheSameWindow() {
        long ts = 1700000000000L;
        engine.recordSample("GET /api", 200, true, 1000, 500, ts, -1, -1);

        SamplerStatistics s = findSampler(engine.buildReportData("t"), "GET /api");
        assertEquals(5000.0, s.getReceivedBytesPerSec(), 0.0001);
        assertEquals(2500.0, s.getSentBytesPerSec(), 0.0001);
    }

    /**
     * The re-test of 16 Dec 2026, F-009: samples that all start and end in one millisecond have no window. JMeter's
     * Aggregate Report shows such a row's Throughput as "∞/sec" and its KB/sec as 0.00 (R07's referee, run on three
     * zero-elapsed rows of one millisecond, 17 Dec 2026). It was charged one millisecond, so 200 such samples read
     * 200000/s, and their bytes as many KB/s.
     */
    @Test
    void throughput_samplesInOneInstantReadAsJMeterReadsThem() {
        long ts = 1700000000000L;
        for (int i = 0; i < 200; i++) {
            engine.recordSample("instant", 0, true, 1000, 500, ts, -1, -1);
        }

        SamplerStatistics s = findSampler(engine.buildReportData("t"), "instant");
        assertEquals(Double.POSITIVE_INFINITY, s.getThroughput(), "JMeter: ∞/sec");
        assertEquals(0.0, s.getReceivedBytesPerSec(), "JMeter: 0.00 KB/sec");
        assertEquals(0.0, s.getSentBytesPerSec(), "JMeter: 0.00 KB/sec");
    }
    // --- Numerical stability and bucket bookkeeping (CORE-13, CORE-17) ---

    @Test
    void standardDeviation_survivesLargeValuesWithSmallSpread() {
        // sumSq/n - mean^2 subtracts two nearly equal huge numbers. Measured, it holds up at
        // hour- and day-scale response times and collapses to exactly 0.0 from about 1e9 ms
        // (~11.5 days) upward — so this is the magnitude where the old formula actually
        // failed, not the hour-scale one the audit estimated. Welford is exact throughout.
        long ts = 1700000000000L;
        long base = 1_000_000_000L;
        long[] values = {base - 2, base - 1, base, base + 1, base + 2};
        for (int i = 0; i < values.length; i++) {
            engine.recordSample("huge", values[i], true, 0, 0, ts + i, -1, -1);
        }

        SamplerStatistics s = findSampler(engine.buildReportData("t"), "huge");
        assertEquals(Math.sqrt(2.0), s.getStandardDeviation(), 0.0001);
        assertTrue(s.getStandardDeviation() > 0, "a real spread must not collapse to zero");
    }

    @Test
    void standardDeviation_matchesTheTextbookValueForOrdinaryData() {
        long ts = 1700000000000L;
        long[] values = {2, 4, 4, 4, 5, 5, 7, 9};   // population std dev = 2
        for (int i = 0; i < values.length; i++) {
            engine.recordSample("classic", values[i], true, 0, 0, ts + i, -1, -1);
        }

        SamplerStatistics s = findSampler(engine.buildReportData("t"), "classic");
        assertEquals(2.0, s.getStandardDeviation(), 0.0001);
    }

    @Test
    void updateActiveThreads_keepsTheValueEvenWithoutAnExistingBucket() {
        // Only pre-existing buckets used to be updated, so a thread count arriving before its
        // sample — or landing in the next second — was silently dropped.
        long ts = 1700000000000L;
        engine.updateActiveThreads(42, ts);

        List<TimeSeriesBucket> buckets = engine.getTimeSeries();
        assertEquals(1, buckets.size(), "the bucket must be created on demand");
        assertEquals(42, buckets.get(0).getActiveThreads());
    }

    private static TimeSeriesBucket bucketAt(List<TimeSeriesBucket> buckets, long ts) {
        return buckets.stream().filter(b -> b.getTimestamp().toEpochMilli() == ts).findFirst()
                .orElseThrow(() -> new AssertionError("no bucket at " + ts));
    }

    @Test
    void everyResponseIsCountedByItsCodeInTheSecondItEnded() {
        // T5: JMeter's Codes per Second, successes included, a response with no code its own series
        long t0 = 1700000000000L;
        engine.recordResponseCode("200", t0 + 100);
        engine.recordResponseCode("200", t0 + 900);
        engine.recordResponseCode("500", t0 + 950);
        engine.recordResponseCode("", t0 + 1200);

        List<TimeSeriesBucket> buckets = engine.getTimeSeries();
        assertEquals(Map.of("200", 2L, "500", 1L), bucketAt(buckets, t0).getResponseCodes());
        assertEquals(Map.of(LiveStatisticsEngine.EMPTY_RESPONSE_CODE, 1L), bucketAt(buckets, t0 + 1000).getResponseCodes());
    }

    @Test
    void aSamplesFiguresGoToTheSecondItEndedAndItsHitToTheSecondItStarted() {
        // T7: JMeter's charts key a sample by its end (TimeStampKeysSelector), Hits per Second by its
        // start. A 1.5 s request started at 0.6 s ends at 2.1 s.
        long t0 = 1700000000000L;
        engine.recordSample("Slow", 1500, false, 800, 80, t0 + 600, 7, 900);
        engine.updateActiveThreads(4, LiveStatisticsEngine.endOf(t0 + 600, 1500));

        List<TimeSeriesBucket> buckets = engine.getTimeSeries();
        TimeSeriesBucket started = bucketAt(buckets, t0);
        TimeSeriesBucket ended = bucketAt(buckets, t0 + 2000);
        assertEquals(1.0, started.getThroughput(), 0.0, "the hit, where it started");
        assertEquals(0, started.getSampleCount(), "no figure of it where it started");
        assertEquals(0.0, ended.getThroughput(), 0.0);
        assertEquals(1, ended.getSampleCount());
        assertEquals(1500.0, ended.getMeanResponseTime(), 0.0);
        assertEquals(100.0, ended.getErrorRate(), 0.0);
        assertEquals(800.0, ended.getPerSamplerData().get("Slow").getReceivedBytes(), 0.0);
        assertEquals(4, ended.getActiveThreads(), "the threads at its end");
        assertEquals(2, buckets.size(), "nothing in the second between");
    }
}
