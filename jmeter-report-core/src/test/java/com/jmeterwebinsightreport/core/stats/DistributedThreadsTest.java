package com.jmeterwebinsightreport.core.stats;

import com.jmeterwebinsightreport.core.assertion.AssertionEvaluator;
import com.jmeterwebinsightreport.core.assertion.AssertionRule;
import com.jmeterwebinsightreport.core.assertion.AssertionStatus;
import com.jmeterwebinsightreport.core.assertion.AssertionTarget;
import com.jmeterwebinsightreport.core.assertion.NotJudged;
import com.jmeterwebinsightreport.core.assertion.Predicate;
import com.jmeterwebinsightreport.core.assertion.RuleResult;
import com.jmeterwebinsightreport.core.comparison.BaselineReader;
import com.jmeterwebinsightreport.core.model.ReportData;
import com.jmeterwebinsightreport.core.model.TimeSeriesBucket;
import com.jmeterwebinsightreport.core.parser.JtlParser;
import com.jmeterwebinsightreport.core.rundata.RunDataWriter;
import com.jmeterwebinsightreport.core.rundata.RunHeader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * The threads of a run on several engines are the threads of all of them together.
 *
 * <p>JMeter's {@code allThreads} is a counter inside one JVM, so a remote engine's row carries that engine's threads
 * alone, and the engine is known by the name in front of its threads' names ({@code -R host1:port,host2} gives
 * {@code host1:port-Users 1-1}) once the samples prove that there are several, or by the Hostname column where it was
 * saved. The rows here have the form JMeter 5.6.3 writes; test-plans/goldens/distributed.jtl is a real run of two
 * engines. What one engine reads, whatever its threads are called: {@link RenamedThreadsTest}.
 */
class DistributedThreadsTest {

    private static final long T0 = 1_700_000_000_000L;

    @TempDir
    Path tempDir;
    private Path lastFile;

    /** A results file, row by row. */
    private static final class Rows {
        final List<String> rows = new ArrayList<>();

        /**
         * A group of one engine, each thread sampling without a pause.
         *
         * @param all the engine's own threads, every group of it together: the allThreads column
         */
        Rows group(String host, String group, int number, int threads, int all, long from, long to, long elapsed) {
            for (int thread = 1; thread <= threads; thread++) {
                for (long at = from; at + elapsed <= to; at += elapsed) {
                    row(host, group + " " + number + "-" + thread, threads, all, at, elapsed);
                }
            }
            return this;
        }

        Rows row(String host, String thread, int grp, int all, long at, long elapsed) {
            rows.add(String.join(",", String.valueOf(T0 + at), String.valueOf(elapsed), "GET /a", "200", "OK",
                    (host.isEmpty() ? "" : host + "-") + thread, "true", String.valueOf(grp), String.valueOf(all)));
            return this;
        }
    }

    private ReportData read(Rows rows) throws IOException {
        return read("", rows.rows);
    }

    private ReportData read(String moreColumns, List<String> rows) throws IOException {
        List<String> lines = new ArrayList<>();
        lines.add("timeStamp,elapsed,label,responseCode,responseMessage,threadName,success,grpThreads,allThreads" + moreColumns);
        lines.addAll(rows);
        Path file = Files.createTempFile(tempDir, "run", ".jtl");
        Files.write(file, lines, StandardCharsets.UTF_8);
        lastFile = file;
        return new JtlParser().parse(file.toFile(), "threads");
    }

    /** The line, by the second from the start of the run. */
    private static Map<Long, Integer> line(ReportData data) {
        Map<Long, Integer> line = new TreeMap<>();
        for (TimeSeriesBucket b : data.getTimeSeries()) {
            line.put((b.getTimestamp().toEpochMilli() - T0) / 1000, b.getActiveThreads());
        }
        return line;
    }

    private static RuleResult judged(ReportData data, Predicate.Op op, double limit) {
        AssertionRule rule = AssertionRule.builder(AssertionTarget.overall(), "maxThreads").id("load")
                .fail(Predicate.of(op, limit)).build();
        return new AssertionEvaluator().evaluate(Collections.singletonList(rule), data).ruleResults().get(0);
    }

    private static void assertThreads(int expected, ReportData data) {
        assertEquals(expected, data.getMetadata().getTotalThreads(), "Max Threads");
        assertEquals(expected, line(data).values().stream().mapToInt(Integer::intValue).max().orElse(0), "the line's highest point");
        assertEquals(AssertionStatus.PASS, judged(data, Predicate.Op.LT, expected).status(), "fail below " + expected);
        assertEquals(AssertionStatus.FAIL, judged(data, Predicate.Op.GTE, expected).status(), "fail from " + expected);
    }

    // ---- engines told apart ----

    @Test
    void twoEnginesCountTogether() throws IOException {
        assertThreads(7, read(new Rows()
                .group("10.0.0.1:1099", "Alpha", 1, 2, 3, 0, 4000, 100).group("10.0.0.1:1099", "Beta", 2, 1, 3, 20, 4000, 100)
                .group("10.0.0.2:1099", "Alpha", 1, 3, 4, 80, 4100, 100).group("10.0.0.2:1099", "Beta", 2, 1, 4, 90, 4100, 100)));
    }

    @Test
    void anEngineGivenWithoutAPortCountsToo() throws IOException {
        // -R load-1,load-2: the port is in the thread's name only where the tester gave one
        assertThreads(24, read(new Rows()
                .group("load-1", "Browse & Search Users", 1, 12, 12, 0, 3000, 200)
                .group("load-2", "Browse & Search Users", 1, 12, 12, 50, 3000, 200)));
    }

    @Test
    void twoEnginesOnOneMachineAreToldApartByTheirPorts() throws IOException {
        List<String> rows = new ArrayList<>();
        new Rows().group("127.0.0.1:1099", "Users", 1, 2, 2, 0, 3000, 100)
                .group("127.0.0.1:1100", "Users", 1, 2, 2, 30, 3000, 100).rows.forEach(r -> rows.add(r + ",one-machine"));
        assertThreads(4, read(",Hostname", rows));
    }

    @Test
    void theHostnameColumnTellsEnginesApartWhereTheNamesDoNot() throws IOException {
        // Results files of two computers put together: the same thread names in both
        List<String> rows = new ArrayList<>();
        new Rows().group("", "Users", 1, 3, 3, 0, 3000, 100).rows.forEach(r -> rows.add(r + ",computer-1"));
        new Rows().group("", "Users", 1, 5, 5, 40, 3000, 100).rows.forEach(r -> rows.add(r + ",computer-2"));
        ReportData data = read(",Hostname", rows);
        assertThreads(8, data);

        // and a report rebuilt from the run's run data, which carries each sample's engine
        File runData = tempDir.resolve("run-data.jsonl").toFile();
        JtlParser parser = new JtlParser();
        try (RunDataWriter writer = new RunDataWriter(runData, new RunHeader(RunHeader.TOOL_JMETER, null, "threads"))) {
            parser.setSampleTap(s -> {
                try {
                    writer.sample(s);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
            parser.parse(lastFile.toFile(), "threads");
        }
        ReportData rebuilt = BaselineReader.read(runData);
        assertThreads(8, rebuilt);
        assertEquals(line(data), line(rebuilt));
    }

    @Test
    void aFileWithTransactionsCountsEveryRowOnce() throws IOException {
        // Engines of 3 and 4 threads, each thread one transaction after the other with its two requests inside
        List<String> rows = new ArrayList<>();
        for (int at = 0; at < 10_000; at += 200) {
            for (int engine = 1; engine <= 2; engine++) {
                for (int thread = 1; thread <= engine + 2; thread++) {
                    String who = ",10.0.0." + engine + ":1099-Users 1-" + thread + ",true," + (engine + 2) + "," + (engine + 2);
                    long start = T0 + at + engine * 30;
                    rows.add(start + ",200,Buy,200,\"Number of samples in transaction : 2, number of failing samples : 0\"" + who);
                    rows.add(start + ",120,Cart,200,OK" + who);
                    rows.add((start + 120) + ",80,Pay,200,OK" + who);
                }
            }
        }
        List<String> withHostname = rows.stream().map(r -> r + ",computer-" + (r.contains("10.0.0.1") ? 1 : 2)).collect(Collectors.toList());
        for (ReportData data : List.of(read("", rows), read(",Hostname", withHostname))) {
            assertThreads(7, data);
            assertEquals(350, data.getTopLevelSampleCount(), "the transactions, each with its requests inside");
            assertEquals(1050, data.getMetadata().getTotalSamples(), "and every row once");
        }
    }

    @Test
    void anotherRunInTheSameFileIsNotAddedToTheEnginesOfTheFirst() throws IOException {
        // Two computers together, a third one alone a minute later, and the two again: they are silent while it runs
        List<String> rows = new ArrayList<>();
        for (int begin : new int[]{0, 120_000}) {
            new Rows().group("", "Users", 1, 3, 3, begin, begin + 3000, 100).rows.forEach(r -> rows.add(r + ",computer-1"));
            new Rows().group("", "Users", 1, 4, 4, begin + 30, begin + 3000, 100).rows.forEach(r -> rows.add(r + ",computer-2"));
        }
        new Rows().group("", "Users", 1, 5, 5, 60_000, 63_000, 100).rows.forEach(r -> rows.add(r + ",computer-3"));
        ReportData data = read(",Hostname", rows);
        assertThreads(7, data);
        assertEquals(5, line(data).get(61L), "the third computer alone");
    }

    @Test
    void aComputerThatTookNoPartInALaterRunIsNotAddedToIt() throws IOException {
        // Computers of 3 and 4 threads together, the first one alone with 20 ten minutes later, and the two again
        List<String> rows = new ArrayList<>();
        for (int begin : new int[]{0, 1_200_000}) {
            new Rows().group("", "Users", 1, 3, 3, begin, begin + 3000, 100).rows.forEach(r -> rows.add(r + ",computer-1"));
            new Rows().group("", "Users", 1, 4, 4, begin + 30, begin + 3000, 100).rows.forEach(r -> rows.add(r + ",computer-2"));
        }
        new Rows().group("", "Users", 1, 20, 20, 600_000, 603_000, 100).rows.forEach(r -> rows.add(r + ",computer-1"));
        ReportData data = read(",Hostname", rows);
        assertThreads(20, data);
        assertEquals(List.of(7, 20, 7), List.of(line(data).get(1L), line(data).get(601L), line(data).get(1201L)));
    }

    @Test
    void veryBusyEnginesAreProvenByAPartOfTheirRows() throws IOException {
        // 200 threads an engine and requests of 16 ms: 25,000 rows a second, more in 5 seconds than are kept
        assertThreads(400, read(new Rows()
                .group("load-1", "Users", 1, 200, 200, 0, 6000, 16).group("load-2", "Users", 1, 200, 200, 5, 6000, 16)));

        // A group of its own on each: only that more run at once than any row counts shows them, whether the stamps are starts or ends
        assertNoNumber(read(new Rows()
                .group("load-1", "Users", 1, 200, 200, 0, 6000, 16).group("load-2", "Checks", 2, 200, 200, 5, 6000, 16)));
    }

    @Test
    void anEngineThatTookTheOthersPlaceCountsInstead() throws IOException {
        // One computer all the time; beside it one of 10 threads, then one of 3 in its place, then the first of them again
        List<String> rows = new ArrayList<>();
        for (int begin : new int[]{0, 50_000}) {
            new Rows().group("", "Users", 1, 10, 10, begin, begin + 5000, 100).rows.forEach(r -> rows.add(r + ",computer-1"));
        }
        new Rows().group("", "Users", 1, 4, 4, 0, 55_000, 1000).rows.forEach(r -> rows.add(r + ",computer-2"));
        new Rows().group("", "Users", 1, 3, 3, 20_300, 35_300, 5000).rows.forEach(r -> rows.add(r + ",computer-3"));
        Map<Long, Integer> line = line(read(",Hostname", rows));
        assertEquals(List.of(14, 7, 7, 14), List.of(line.get(2L), line.get(27L), line.get(28L), line.get(52L)));
    }

    @Test
    void computersWhoseRequestsNeverOverlapAreAddedUpWhenTheyComeClose() throws IOException {
        List<String> rows = new ArrayList<>();
        for (int at = 0; at < 10_000; at += 2000) { // nine turns: too few to count by themselves
            rows.add(new Rows().row("", "Users 1-1", 3, 3, at, 100).rows.get(0) + ",computer-1");
            rows.add(new Rows().row("", "Users 1-1", 4, 4, at + 400, 100).rows.get(0) + ",computer-2");
        }
        assertThreads(7, read(",Hostname", rows));
    }

    /**
     * Engines of 3 and 4 threads that send in turn, all their threads a request each, never within a second of each other.
     *
     * @param later how long after the first engine the second one sends, in every {@code pause}
     */
    private ReportData rareRequests(long from, int turns, long pause, long later) throws IOException {
        List<String> rows = new ArrayList<>();
        for (int turn = 0; turn <= turns; turn++) {
            int engine = turn % 2;
            for (int thread = 1; thread <= 3 + engine; thread++) {
                rows.add(new Rows().row("", "Users 1-" + thread, 3 + engine, 3 + engine, from + turn / 2 * pause + engine * later, 100)
                        .rows.get(0) + ",computer-" + (engine + 1));
            }
        }
        return read(",Hostname", rows);
    }

    @Test
    void computersWhoseRareRequestsTakeTurnsAreAddedUp() throws IOException {
        long[][] pausesAndLater = {{10_000, 5000}, {30_000, 1500}, {30_000, 20_000}, {60_000, 20_000}, {90_000, 20_000}, {120_000, 2500}};
        for (long[] p : pausesAndLater) {
            ReportData data = rareRequests(0, (int) (2 * 1_800_000 / p[0]), p[0], p[1]);
            assertThreads(7, data);
            assertEquals(false, data.getMetadata().isComputersApart(), "a note");
        }
    }

    @Test
    void tooFewTurnsAreNoProofAndTheReportSaysSo() throws IOException {
        // Runs one after the other take turns too, one for each new run
        for (long from : new long[]{0, 1_770_000}) { // the second time over the end of a block of ActiveThreads.Times
            ReportData enough = rareRequests(from, 10, 10_000, 5000);
            assertThreads(7, enough);
            assertEquals(false, enough.getMetadata().isComputersApart());
            ReportData tooFew = rareRequests(from, 9, 10_000, 5000);
            assertThreads(4, tooFew);
            assertEquals(true, tooFew.getMetadata().isComputersApart());
        }
        // A turn after more than a minute shows nothing
        ReportData tooRare = rareRequests(0, 40, 180_000, 90_000);
        assertThreads(4, tooRare);
        assertEquals(true, tooRare.getMetadata().isComputersApart());
    }

    @Test
    void enginesThatAllPauseForHalfAMinuteStillCount() throws IOException {
        List<String> rows = new ArrayList<>();
        for (int begin : new int[]{0, 40_000}) {
            new Rows().group("", "Users", 1, 3, 3, begin, begin + 5000, 100).rows.forEach(r -> rows.add(r + ",computer-1"));
        }
        // The other computer goes on two seconds later
        new Rows().group("", "Users", 1, 4, 4, 0, 5000, 100).group("", "Users", 1, 4, 4, 42_000, 45_000, 100)
                .rows.forEach(r -> rows.add(r + ",computer-2"));
        ReportData data = read(",Hostname", rows);
        assertEquals(List.of(7, 7, 7), List.of(line(data).get(1L), line(data).get(41L), line(data).get(43L)));
    }

    @Test
    void enginesWhoseNamesShareTheirLastPartAreEachCounted() throws IOException {
        Rows rows = new Rows();
        int later = 0;
        for (String host : new String[]{"eu-1", "eu-2", "us-1", "us-2"}) {
            rows.group(host, "Users", 1, 2, 3, later, 4000, 100).group(host, "Buyers", 2, 1, 3, later, 4000, 100);
            later += 20;
        }
        assertThreads(12, read(rows));
    }

    @Test
    void groupsWhoseNamesShareTheirLastPartAreNotEnginesOfTheirOwn() throws IOException {
        // The thread group of the set up is number 1, and so is the first of the test itself
        for (String[] groups : new String[][]{{"setup-shop", "browse-shop", "buy-shop"},
                {"Set up - Shop", "Browse - Shop", "Buy - Shop"}}) {
            Rows rows = new Rows();
            for (int later : new int[]{0, 30}) {
                String host = later == 0 ? "10.0.0.1" : "10.0.0.2";
                rows.group(host, groups[0], 1, 1, 1, later, 1000 + later, 100)
                        .group(host, groups[1], 1, 2, 5, 1000 + later, 5000, 100).group(host, groups[2], 2, 3, 5, 1000 + later, 5000, 100);
            }
            assertThreads(10, read(rows));
            // and with one engine lost in the set up, whose other groups have no second name to compare
            rows = new Rows().group("10.0.0.2", groups[0], 1, 1, 1, 0, 500, 100).group("10.0.0.1", groups[0], 1, 1, 1, 0, 1000, 100)
                    .group("10.0.0.1", groups[1], 1, 2, 5, 1000, 4000, 100).group("10.0.0.1", groups[2], 2, 3, 5, 1000, 4000, 100);
            assertThreads(5, read(rows));
        }
    }

    @Test
    void enginesWithRareRequestsAreProvenByTheOnesThatMeet() throws IOException {
        // 5 threads an engine, a request of about 100 ms every 2 s, for 5 minutes: seldom more than two requests at once
        Random random = new Random(290);
        Rows rows = new Rows();
        for (String host : new String[]{"10.0.0.1:1099", "10.0.0.2:1099"}) {
            for (int thread = 1; thread <= 5; thread++) {
                for (long at = random.nextInt(2000); at < 300_000; at += 1000 + random.nextInt(2000)) {
                    rows.row(host, "Users 1-" + thread, 5, 5, at, 80 + random.nextInt(40));
                }
            }
        }
        assertThreads(10, read(rows));
    }

    @Test
    void enginesWhoseRequestsMeetOnlyNowAndThenAreProvenByTheLongOnes() throws IOException {
        // One request of a second every 20 s, on each engine
        Rows rows = new Rows();
        for (long at = 0; at < 200_000; at += 20_000) {
            rows.row("load-1", "Users 1-1", 1, 1, at, 1000).row("load-2", "Users 1-1", 1, 1, at + 300, 1000);
        }
        assertThreads(2, read(rows));
    }

    @Test
    void imagesDownloadedInParallelAreTheirRequestsThread() throws IOException {
        // Embedded resources: one thread's name on requests side by side, inside its page. A JMeter older than 5 gives
        // them a label of their own
        for (String image : new String[]{"GET /a-0", "logo.png"}) {
            Rows rows = new Rows();
            for (int engine = 1; engine <= 2; engine++) {
                for (int thread = 1; thread <= 25; thread++) {
                    for (long at = engine * 30; at < 5000; at += 100) {
                        String name = "load-" + engine + "-Users 1-" + thread;
                        rows.row("", name, 25, 25, at, 100);
                        for (int part = 0; part < 3; part++) {
                            rows.rows.add(String.join(",", "" + (T0 + at + 30 + part * 10), "40", image, "200", "OK", name, "true", "25", "25"));
                        }
                    }
                }
            }
            assertThreads(50, read(rows));
            // and in a file that somebody sorted by its time stamps: many rows between a page and its images
            Collections.sort(rows.rows);
            assertThreads(50, read(rows));
        }
    }

    @Test
    void anEngineWithThreadsThatSendNothingCountsThemToo() throws IOException {
        // 3 threads with requests and 2 without: the rows count 5 an engine, and more requests run at once than that
        assertThreads(10, read(new Rows()
                .group("load-1", "Users", 1, 3, 5, 0, 4000, 100).group("load-2", "Users", 1, 3, 5, 30, 4000, 100)));
    }

    // ---- engines that do not run side by side all the time ----

    @Test
    void anEngineCountsFromItsFirstSampleToItsLast() throws IOException {
        ReportData data = read(new Rows()
                .group("10.0.0.1:1099", "Users", 1, 3, 3, 0, 8000, 100)
                .group("10.0.0.2:1099", "Users", 1, 4, 4, 3030, 11_000, 100));
        assertThreads(7, data);
        Map<Long, Integer> line = line(data);
        assertEquals(3, line.get(1L), "the first engine alone");
        assertEquals(7, line.get(5L), "both");
        assertEquals(4, line.get(9L), "the first engine is done, or dead: its rows stop");
    }

    @Test
    void aRowWhoseNameSaysNothingStillCounts() throws IOException {
        // A script called the last sample's thread "alice": it is one of an engine's, and no other row ends in its second
        assertEquals(3, line(read(new Rows()
                .group("load-1", "Users", 1, 3, 3, 0, 4000, 100).group("load-2", "Users", 1, 3, 3, 30, 4000, 100)
                .row("", "alice", 3, 3, 5500, 100))).get(5L));
    }

    @Test
    void anEngineThatStartsWhereAnotherOneEndedIsNotAddedToIt() throws IOException {
        List<String> rows = new ArrayList<>();
        new Rows().group("", "Users", 1, 3, 3, 0, 2500, 100).rows.forEach(r -> rows.add(r + ",computer-1"));
        new Rows().group("", "Users", 1, 4, 4, 2500, 5000, 100).rows.forEach(r -> rows.add(r + ",computer-2"));
        ReportData data = read(",Hostname", rows);
        assertThreads(4, data);
        assertEquals(4, line(data).get(2L), "both ran in this second, and never at once");
    }

    @Test
    void anEngineThatSendsNothingForAWhileStillCounts() throws IOException {
        ReportData data = read(new Rows()
                .group("10.0.0.1:1099", "Users", 1, 3, 3, 0, 15_000, 100)
                .group("10.0.0.2:1099", "Users", 1, 4, 4, 30, 4000, 100).group("10.0.0.2:1099", "Users", 1, 4, 4, 14_030, 15_000, 100));
        assertThreads(7, data);
        assertEquals(Collections.nCopies(15, 7), new ArrayList<>(line(data).values()).subList(0, 15));
    }

    @Test
    void enginesWhoseLongRequestsEndAtOtherTimesCountTogether() throws IOException {
        assertThreads(7, read(new Rows()
                .group("10.0.0.1:1099", "Users", 1, 3, 3, 0, 30_000, 5001).group("10.0.0.2:1099", "Users", 1, 4, 4, 200, 36_000, 7002)));
    }

    @Test
    void theHighestCountsOfTwoEnginesAtDifferentTimesAreNotAddedUp() throws IOException {
        // An engine's count goes up and down in one second: 5 and 1, then 1 and 5, never 10
        Rows rows = new Rows();
        for (int second = 0; second < 4; second++) {
            for (int tenth = 0; tenth < 10; tenth++) {
                for (int thread = 1; thread <= 5; thread++) {
                    int first = tenth < 5 ? 5 : 1;
                    if (thread <= first) {
                        rows.row("10.0.0.1:1099", "Users 1-" + thread, first, first, second * 1000 + tenth * 100, 60);
                    }
                    if (thread <= 6 - first) {
                        rows.row("10.0.0.2:1099", "Users 1-" + thread, 6 - first, 6 - first, second * 1000 + tenth * 100 + 30, 60);
                    }
                }
            }
        }
        assertThreads(6, read(rows));
    }

    @Test
    void theOrderTheRowsArriveInDoesNotMatter() throws IOException {
        Rows rows = new Rows()
                .group("10.0.0.1:1099", "Users", 1, 3, 3, 0, 4000, 170).group("10.0.0.1:1099", "Users", 1, 2, 2, 4000, 6000, 130)
                .group("10.0.0.2:1099", "Users", 1, 4, 4, 1500, 7000, 230);
        ReportData inOrder = read(rows);
        assertThreads(7, inOrder);
        Collections.shuffle(rows.rows, new Random(290));
        ReportData shuffled = read(rows);
        assertEquals(line(inOrder), line(shuffled));
        assertEquals(inOrder.getMetadata().getTotalThreads(), shuffled.getMetadata().getTotalThreads());
    }

    // ---- one engine ----

    @Test
    void oneEngineReadsItsOwnCountWhateverItsGroupsAreCalled() throws IOException {
        assertThreads(9, read(new Rows()
                .group("", "shop:8080-Set up", 1, 1, 1, 0, 1000, 100)
                .group("", "shop:8080-Users", 1, 4, 9, 1000, 5000, 100).group("", "shop:8081-Users", 2, 5, 9, 1000, 5000, 100)
                .group("", "shop:8080-Clean up", 1, 1, 1, 5000, 6000, 100)));
        assertThreads(5, read(new Rows().group("10.0.0.1:1099", "Users", 1, 5, 5, 0, 3000, 100)));
    }

    @Test
    void aClockSetBackBetweenTwoGroupsIsNoSecondEngine() throws IOException {
        // The set up ends at 1000 ms and the test begins at 985, both as group 1 of one JVM
        assertThreads(5, read(new Rows()
                .group("", "Set up - Shop", 1, 1, 1, 0, 1000, 100).group("", "Browse - Shop", 1, 5, 5, 985, 4000, 100)));
        assertThreads(5, read(new Rows()
                .group("", "setup-shop", 1, 1, 1, 0, 1000, 100).group("", "browse-shop", 1, 5, 5, 999, 4000, 100)));
    }

    @Test
    void threadsAScriptRenamedAreNotEngines() throws IOException {
        Rows rows = new Rows();
        String[] users = {"alice", "bob", "carol"};
        for (int thread = 1; thread <= 3; thread++) {
            for (long at = 0; at < 3000; at += 100) {
                rows.row(users[thread - 1], "Users 1-" + thread, 3, 3, at, 100);
                rows.row("", users[thread - 1], 3, 3, at, 50);
            }
        }
        assertThreads(3, read(rows));
    }

    // ---- engines the data cannot tell apart ----

    /** Not known, so not judged: no figure, no line, and a rule that decides nothing. */
    private static void assertNoNumber(ReportData data) {
        assertEquals(false, data.getMetadata().isTotalThreadsKnown());
        assertEquals(NotJudged.NO_VALUE, judged(data, Predicate.Op.LT, 4).notJudged());
        assertEquals(Collections.nCopies(3, 0), new ArrayList<>(line(data).values()).subList(0, 3), "no line either");
    }

    /** F-859: a pause that both make is no second run. The number of the one's threads says nothing of the other's. */
    @Test
    void enginesThatCannotBeToldApartAreNotCalledTwoRuns() throws IOException {
        ReportData data = read(new Rows()
                .group("", "Buyers", 1, 3, 3, 0, 4000, 100).group("", "Sellers", 1, 4, 4, 50, 4000, 100)
                .group("", "Buyers", 1, 3, 3, 34_000, 38_000, 100).group("", "Sellers", 1, 4, 4, 34_050, 38_000, 100));
        assertNoNumber(data);
        assertNull(data.getMetadata().getSecondRun());
    }

    @Test
    void enginesThatCannotBeToldApartGiveNoNumber() throws IOException {
        // Two results files of two test plans put together: both have a thread 1-1 at the same time, so the rows are of
        // two JVMs at least, and nothing in them says how many
        assertNoNumber(read(new Rows()
                .group("", "Buyers", 1, 3, 3, 0, 4000, 100).group("", "Sellers", 1, 4, 4, 50, 4000, 100)));
        // what stands in front of "- Shop" is no host: a host has no space in its name
        assertNoNumber(read(new Rows()
                .group("", "North - Shop", 1, 3, 3, 0, 4000, 100).group("", "South - Shop", 1, 4, 4, 50, 4000, 100)));
    }

    @Test
    void enginesThatEachRunAGroupOfTheirOwnGiveNoNumber() throws IOException {
        // An If Controller, or a thread count by a property: no number runs on both. 9 requests at once where the
        // rows count 5 at most is more than one JVM, and nothing says which group is whose
        assertNoNumber(read(new Rows()
                .group("10.0.0.1:1099", "Load", 1, 5, 5, 0, 4000, 100).group("10.0.0.2:1099", "Check", 2, 4, 4, 30, 4000, 100)));
    }

    @Test
    void threadsAScriptRenamedOnTwoEnginesGiveNoNumber() throws IOException {
        Rows rows = new Rows();
        for (int engine = 1; engine <= 2; engine++) {
            for (int thread = 1; thread <= 3; thread++) {
                for (int sample = 0; sample < 50; sample++) {
                    rows.row("user" + (sample * 3 + thread) % 20 + "-10.0.0." + engine, "Users 1-" + thread, 3, 3, sample * 100 + engine * 30, 100);
                }
            }
        }
        assertNoNumber(read(rows));
        // and with pauses, and a name for every sample: no more requests at once than threads, and no two names twice
        Rows withPauses = new Rows();
        for (int engine = 1; engine <= 2; engine++) {
            for (int thread = 1; thread <= 3; thread++) {
                for (int sample = 0; sample < 50; sample++) {
                    withPauses.row("user" + (sample * 6 + thread * 2 + engine) + "-10.0.0." + engine, "Users 1-" + thread, 3, 3,
                            sample * 600 + thread * 200 + engine * 30, 100);
                }
            }
        }
        assertNoNumber(read(withPauses));
        // and a name for every sample: more names than are kept, and more requests at once than the rows count
        for (int i = 0; i < rows.rows.size(); i++) {
            rows.rows.set(i, rows.rows.get(i).replaceAll("user\\d+-", "user" + i + "-"));
        }
        for (int engine = 1; engine <= 2; engine++) {
            for (int sample = 0; sample < 600; sample++) {
                rows.row("user" + (engine * 1000 + sample) + "-10.0.0." + engine, "Users 1-1", 3, 3, 5000 + sample * 100, 100);
            }
        }
        assertNoNumber(read(rows));
    }

    @Test
    void aFileTooShortToProveTwoEnginesReadsTheBusiestOne() throws IOException {
        // The limit of a results file: its names alone prove nothing. With the Hostname column it does tell
        Rows rows = new Rows().row("load-1", "Users 1-1", 1, 1, 0, 40).row("load-2", "Users 1-1", 1, 1, 30, 40);
        assertThreads(1, read(rows));
        assertThreads(2, read(",Hostname", List.of(rows.rows.get(0) + ",load-1", rows.rows.get(1) + ",load-2")));
    }
}
