package com.jmeterwebinsightreport.core.stats;

import com.jmeterwebinsightreport.core.comparison.BaselineReader;
import com.jmeterwebinsightreport.core.model.ReportData;
import com.jmeterwebinsightreport.core.model.TimeSeriesBucket;
import com.jmeterwebinsightreport.core.parser.JtlParser;
import com.jmeterwebinsightreport.core.rundata.RunDataWriter;
import com.jmeterwebinsightreport.core.rundata.RunHeader;
import com.jmeterwebinsightreport.core.rundata.RunSample;
import com.jmeterwebinsightreport.core.rundata.SampleFeed;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * One JMeter reads its own highest {@code allThreads}, whatever a script calls its threads.
 *
 * <p>A post-processor may rename a sample's thread ({@code prev.setThreadName(user + "-" + prev.getThreadName())}): JMeter
 * writes the new name to the results file and hands it to the listeners. The runs here are of one JVM, whose threads each
 * run one sample at a time, and the expected figures are read off the rows: the highest count, by second and over all.
 */
class RenamedThreadsTest {

    private static final long T0 = 1_700_000_000_000L;

    @TempDir
    Path tempDir;
    private Path lastFile;

    /** What a script calls a thread for one sample. */
    private interface Name {
        String of(int thread, int sample, Random random);
    }

    private static final class Run {
        final List<RunSample> samples = new ArrayList<>();
        final Map<Long, Integer> highest = new TreeMap<>();
        /** The computer's name in the Hostname column, or null for a file without it. */
        String hostname;
        /** The column of the threads: JMeter writes grpThreads, the count of the thread group alone, and allThreads. */
        String threadsColumn = "allThreads";

        void add(String thread, String label, String message, long start, long elapsed, int threads) {
            add(thread, label, message, start, elapsed, threads, 0);
        }

        void add(String thread, String label, String message, long start, long elapsed, int threads, long idle) {
            RunSample s = new RunSample(label, start, elapsed, true);
            s.user = thread;
            s.code = "200";
            s.message = message;
            s.threads = threads;
            s.idle = idle;
            s.hostname = hostname;
            samples.add(s);
            highest.merge(LiveStatisticsEngine.endOf(start, elapsed) / 1000 * 1000, threads, Math::max);
        }
    }

    /** One JVM: every thread samples for the whole run, each sample under the name the script gives it. */
    private static Run run(int threads, int seconds, int pause, Name name, Random random) {
        Run run = new Run();
        for (int thread = 1; thread <= threads; thread++) {
            long at = T0 + random.nextInt(50);
            for (int sample = 0; at < T0 + seconds * 1000L; sample++) {
                long elapsed = 40 + random.nextInt(80);
                run.add(name.of(thread, sample, random), "GET /a", "OK", at, elapsed, threads);
                at += elapsed + (pause == 0 ? 0 : random.nextInt(pause));
            }
        }
        return run;
    }

    private static void assertAsJMeterCounted(String what, Run run, ReportData data) {
        assertEquals(run.highest.values().stream().mapToInt(Integer::intValue).max().orElse(0),
                data.getMetadata().getTotalThreads(), what + ": Max Threads");
        assertEquals(true, data.getMetadata().isTotalThreadsKnown(), what + ": known");
        Map<Long, Integer> line = new TreeMap<>();
        for (TimeSeriesBucket b : data.getTimeSeries()) {
            if (run.highest.containsKey(b.getTimestamp().toEpochMilli())) {
                line.put(b.getTimestamp().toEpochMilli(), b.getActiveThreads());
            }
        }
        assertEquals(run.highest, line, what + ": the line");
    }

    private ReportData fromAFile(Run run) throws IOException {
        List<String> lines = new ArrayList<>();
        lines.add("timeStamp,elapsed,label,responseCode,responseMessage,threadName,success," + run.threadsColumn + ",IdleTime"
                + (run.hostname == null ? "" : ",Hostname"));
        for (RunSample s : run.samples) {
            lines.add(String.join(",", "" + s.start, "" + s.elapsed, s.name, s.code, "\"" + s.message + "\"",
                    "\"" + s.user + "\"", "true", "" + s.threads, "" + s.idle) + (run.hostname == null ? "" : "," + s.hostname));
        }
        Path file = Files.createTempFile(tempDir, "run", ".jtl");
        Files.write(file, lines);
        lastFile = file;
        return new JtlParser().parse(file.toFile(), "threads");
    }

    /** As the listener gives them: {@code engine} is the remote host's name, or "" for this computer. */
    private static ReportData fromTheListener(Run run, String engine) {
        LiveStatisticsEngine statistics = new LiveStatisticsEngine();
        for (RunSample s : run.samples) {
            s.engine = engine;
            SampleFeed.feed(statistics, s, null);
        }
        return statistics.buildReportData("threads");
    }

    private void assertAsJMeterCounted(String what, Run run) throws IOException {
        assertAsJMeterCounted(what + ", a results file", run, fromAFile(run));
        assertAsJMeterCounted(what + ", the listener", run, fromTheListener(run, ""));
        assertAsJMeterCounted(what + ", the listener and one remote engine", run, fromTheListener(run, "10.0.0.1:1099"));
    }

    @Test
    void aUserPutInFrontOfTheThreadsName() throws IOException {
        for (int users : new int[]{20, 50, 200}) {
            for (String between : new String[]{"-", " ", "_"}) {
                int[] next = {0};
                assertAsJMeterCounted(users + " users, '" + between + "'", run(5, 20, 0,
                        (thread, sample, r) -> "user" + (next[0]++ % users + 1) + between + "Users 1-" + thread, new Random(users)));
            }
        }
    }

    @Test
    void theStepPutInPlaceOfTheGroupsName() throws IOException {
        String[] steps = {"Login", "Buy", "Pay-Shop", "Exit-Shop"};
        assertAsJMeterCounted("steps", run(3, 20, 0, (thread, sample, r) -> steps[sample % 4] + " 1-" + thread, new Random(1)));
    }

    @Test
    void theUserAloneAndRowsJMeterWroteWithTheThreadsOwnName() throws IOException {
        // A transaction's row and a request's redirects keep the name JMeter gave them; the request was renamed
        for (String style : new String[]{"%s", "%s-Users 1-%d", "%s Users 1-%d", "%s-Users 1-%d, no messages"}) {
            boolean messages = !style.endsWith("no messages");
            Run run = new Run();
            Random random = new Random(7);
            for (int thread = 1; thread <= 4; thread++) {
                long at = T0 + thread * 13;
                for (int pass = 0; at < T0 + 20_000; pass++) {
                    long begin = at;
                    String own = "Users 1-" + thread;
                    int requests = pass % 2 == 0 ? 3 : 1;
                    for (int request = 0; request < requests; request++) {
                        at += 40;
                        long elapsed = 60 + random.nextInt(100);
                        run.add(String.format(style.replace(", no messages", ""), "user" + (pass * 4 + thread) % 30, thread), "GET /" + request, "OK", at, elapsed, 4);
                        run.add(own, "GET /" + request + "-0", "OK", at, elapsed / 2, 4);
                        run.add(own, "GET /" + request + "-1", "OK", at + elapsed / 2, elapsed - elapsed / 2, 4);
                        at += elapsed;
                    }
                    // without its pauses, as JMeter writes it by default: it seems to end while its last request runs.
                    // The message says that it is a transaction, or, where messages are not saved, its pauses do
                    if (messages) {
                        run.add(own, "Checkout", "Number of samples in transaction : " + requests + ", number of failing samples : 0",
                                begin, at - begin - 40 * requests, 4);
                    } else {
                        run.add(own, "Checkout", "", begin, at - begin - 40 * requests, 4, 40 * requests);
                    }
                }
            }
            assertAsJMeterCounted(style, run);
        }
    }

    @Test
    void numbersAScriptMadeUp() throws IOException {
        // "<tenant>-<shop> <shop's number>-<till>" looks like JMeter's own form and counts something else
        assertAsJMeterCounted("tills", run(6, 30, 0, (thread, sample, r) ->
                "tenant" + r.nextInt(3) + "-Shop 1-" + (r.nextInt(6) + 1), new Random(3)));
        assertAsJMeterCounted("many tills", run(6, 30, 300, (thread, sample, r) ->
                (r.nextBoolean() ? "north" : "south") + "-Shop " + r.nextInt(4) + "-" + r.nextInt(400), new Random(4)));
        assertAsJMeterCounted("a city for each thread", run(10, 20, 0, (thread, sample, r) ->
                (thread <= 5 ? "london" : "paris") + "-Shop 1-" + (thread - 1) % 5, new Random(5)));
        // Two threads always use one number, each in its own city, and no name is ever used twice at once
        Run customers = new Run();
        for (int thread = 0; thread < 4; thread++) {
            for (int sample = 0; sample < 200; sample++) {
                customers.add((thread % 2 == 0 ? "london" : "paris") + "-Shop 1-" + (sample % 40 * 2 + thread / 2), "GET /a", "OK",
                        T0 + thread * 20 + sample * 100, 100, 4);
            }
        }
        assertAsJMeterCounted("a number for each customer", customers);
    }

    @Test
    void redirectsAndImagesBesideNumbersAScriptMadeUp() throws IOException {
        // The request was renamed, and what JMeter sent for it keeps the thread's own name: two names, one thread
        Run run = new Run();
        for (int sample = 0; sample < 200; sample++) {
            for (int thread = 1; thread <= 5; thread++) {
                run.add("Store " + (sample + thread) % 9 + "-" + (thread + 20), "GET /a", "OK", T0 + thread * 37 + sample * 100, 100, 5);
            }
            // five threads write at once, so not every request has its own sub-results right after it
            for (int thread = 1; thread <= 5; thread++) {
                long at = T0 + thread * 37 + sample * 100;
                run.add("Users 1-" + thread, "GET /a-0", "OK", at, 40, 5);
                run.add("Users 1-" + thread, "GET /a-1", "OK", at + 40, 50, 5);
                run.add("Users 1-" + thread, "GET /a-2", "OK", at + 45, 70, 5); // the clock went on by a tick meanwhile
            }
        }
        assertAsJMeterCounted("stores", run);
    }

    @Test
    void redirectedPicturesDownloadedInParallel() throws IOException {
        // JMeter's rows of such a page: what a picture's redirects wrote has no thread, or a download thread, and counts 0
        for (String hostname : new String[]{null, "laptop"}) {
            for (String user : new String[]{"", "user%d-"}) {
                Run run = new Run();
                run.hostname = hostname;
                for (int page = 0; page < 200; page++) {
                    for (int thread = 1; thread <= 5; thread++) {
                        long at = T0 + thread * 37 + page * 100;
                        String own = "Users 1-" + thread;
                        String download = "ResDownload-Thread-" + (page + thread) % 8;
                        run.add(String.format(user, (page + thread) % 9) + own, "Page", "OK", at, 78, 5);
                        run.add(own, "Page-0", "OK", at, 37, 5);
                        run.add(own, "Page-1", "OK", at + 40, 30, 5);
                        run.add(own, "Page-2", "OK", at + 41, 37, 5);
                        run.add("", "Page-0", "Found", at + 41, 12, 0);
                        run.add(download, "Page-1", "Found", at + 53, 12, 0);
                        run.add(download, "Page-2", "OK", at + 65, 13, 0);
                    }
                }
                assertAsJMeterCounted("pages, host name " + hostname + ", users '" + user + "'", run);
            }
        }
    }

    @Test
    void aFileThatHoldsTheTimeEachSampleEnded() throws IOException {
        // sampleresult.timestamp.start=false. One thread at a time, a long request and then a short one: read as starts,
        // the stamps say that both ran at once
        Run run = new Run();
        long at = T0;
        for (int thread = 1; thread <= 60; thread++) {
            long elapsed = thread % 2 == 0 ? 800 : 100;
            at += elapsed;
            run.add("user" + thread % 7 + "-Users 1-" + thread, "GET /a", "OK", at, elapsed, 1);
        }
        assertAsJMeterCounted("one thread at a time", run);
        // and a request whose last redirect ended just before it, with the label a JMeter older than 5 gives it
        run = new Run();
        for (int sample = 1; sample <= 100; sample++) {
            run.add("user" + sample % 7 + "-Users 1-1", "GET /a", "OK", T0 + sample * 300, 300, 1);
            run.add("Users 1-1", "https://shop.example/login", "OK", T0 + sample * 300 - 30, 100, 1);
        }
        assertAsJMeterCounted("a redirect", run);
        // the same with a number the script made up, on two threads
        run = new Run();
        for (int sample = 1; sample <= 100; sample++) {
            for (int thread = 1; thread <= 2; thread++) {
                long end = T0 + sample * 300 + thread * 40;
                run.add("Store " + (sample + thread) % 9 + "-2" + thread, "GET /a", "OK", end, 300, 2);
                run.add("Users 1-" + thread, "GET /a-0", "OK", end - 100, 200, 2);
            }
        }
        assertAsJMeterCounted("a redirect of a renamed request", run);
    }

    @Test
    void theParallelControllersThreads() throws IOException {
        // bzm - Parallel Controller: "<the thread> - <controller> - <sampler>", side by side, and allThreads counts the parent alone
        for (int[] threadsAndItems : new int[][]{{2, 6}, {4, 2}}) {
            Run run = new Run();
            for (int thread = 1; thread <= threadsAndItems[0]; thread++) {
                for (long at = T0 + thread * 30; at < T0 + 20_000; at += 200) {
                    for (int item = 1; item <= threadsAndItems[1]; item++) {
                        run.add("Users 1-" + thread + " - Parallel - Case 1-" + item, "GET /" + item, "OK", at + item, 150, threadsAndItems[0]);
                    }
                }
            }
            assertAsJMeterCounted(threadsAndItems[0] + " threads, " + threadsAndItems[1] + " in parallel", run);
        }
    }

    @Test
    void aClockSetBackDuringTheRun() throws IOException {
        for (int back : new int[]{1, 15, 90}) {
            Run run = new Run();
            for (int thread = 1; thread <= 5; thread++) {
                for (int sample = 0; sample < 200; sample++) {
                    long at = T0 + thread + sample * 100L - (sample >= 100 ? back : 0);
                    run.add("user" + (sample * 5 + thread) % 7 + "-Users 1-" + thread, "GET /a", "OK", at, 100, 5);
                }
            }
            assertAsJMeterCounted(back + " ms back", run);
            // and between the set up and the test, both group 1 of the JVM
            for (String[] groups : new String[][]{{"setup-shop", "browse-shop"}, {"Set up - Shop", "Browse - Shop"}}) {
                Run two = new Run();
                two.add(groups[0] + " 1-1", "GET /a", "OK", T0, 1000, 1);
                for (int thread = 1; thread <= 5; thread++) {
                    for (int sample = 0; sample < 30; sample++) {
                        two.add(groups[1] + " 1-" + thread, "GET /a", "OK", T0 + 1000 - back + sample * 100L, 100, 5);
                    }
                }
                assertAsJMeterCounted(groups[0] + ", " + back + " ms back", two);
            }
        }
    }

    @Test
    void aClockSetBackEveryFiveSeconds() throws IOException {
        // JMeter reads the computer's clock again every five seconds, here each time a tick behind
        Run run = new Run();
        long at = T0;
        for (int sample = 0; sample < 1200; sample++) {
            run.add((sample % 2 == 0 ? "ann" : "bob") + "-Users 1-1", "GET /a", "OK", at, 100, 1);
            at += sample % 50 == 49 ? 85 : 100;
        }
        assertAsJMeterCounted("two minutes", run);
    }

    @Test
    void aClockSetBackWhileLongRequestsRun() throws IOException {
        // A sample keeps the clock it began with. So the first request of each thread after the step begins before the
        // last one of the old clock ended, and that is spread over as many seconds as the requests last
        for (int back : new int[]{16, 90}) {
            for (int names : new int[]{2, 1000}) {
                Run run = new Run();
                for (int thread = 1; thread <= 20; thread++) {
                    long elapsed = 4000 + thread * 37;
                    long at = thread * 200;
                    for (int sample = 0; at < 60_000; sample++) {
                        long steps = back == 16 ? at / 5000 % 2 : at / 30_000; // a tick to and fro, or once in the run
                        run.add("user" + (sample + thread * 7) % names + "-Users 1-" + thread, "GET /a", "OK",
                                T0 + at - steps * back, elapsed, 20);
                        at += elapsed;
                    }
                }
                assertAsJMeterCounted(back + " ms back, " + names + " names", run);
            }
        }
    }

    @Test
    void aFirstSampleThatTookNoTime() throws IOException {
        Run run = new Run();
        run.add("Users 1-1", "GET /a", "OK", T0 + 99, 0, 4);
        run.add("Users 1-1", "GET /a", "OK", T0 + 500, 40, 1);
        assertAsJMeterCounted("0 ms", run);
        run = new Run();
        run.add("Users 1-1", "GET /a", "OK", T0 + 999, 0, 1);
        run.add("Users 1-1", "GET /a", "OK", T0 + 1500, 40, 1);
        assertAsJMeterCounted("0 ms alone in its second", run);
    }

    /** Runs one after the other in one file, each a new JMeter, the computer under another name each time. */
    private static Run runs(String[] hostnames, int[] threads, long pause, long[] elapsedOf, boolean stampedAtTheEnd) {
        Run runs = new Run();
        long begin = T0;
        for (int i = 0; i < threads.length; i++) {
            runs.hostname = hostnames[i];
            long elapsed = elapsedOf[i % elapsedOf.length];
            for (int thread = 1; thread <= threads[i]; thread++) {
                for (int sample = 0; sample < 20; sample++) {
                    runs.add("Users 1-" + thread, "GET /a", "OK", begin + (sample + (stampedAtTheEnd ? 1 : 0)) * elapsed, elapsed, threads[i]);
                }
            }
            begin += 20 * elapsed + pause;
        }
        return runs;
    }

    @Test
    void runsOneAfterTheOtherOnAComputerWhoseNameChanged() throws IOException {
        // A laptop at home, in the office and at home again. A JMeter keeps one name, and a new one takes over a second to start
        String[] names = {"laptop", "laptop.office.example", "laptop"};
        assertAsJMeterCounted("3 threads each time", runs(names, new int[]{3, 3, 3}, 600_000, new long[]{100}, false));
        assertAsJMeterCounted("5, 5 and 1", runs(names, new int[]{5, 5, 1}, 600_000, new long[]{100}, false));
        assertAsJMeterCounted("started by a script, right after each other", runs(names, new int[]{5, 5, 1}, 1100, new long[]{3000}, false));
        assertAsJMeterCounted("the same, stamped at the end", runs(names, new int[]{5, 5, 1}, 1100, new long[]{3000}, true));
        // Read as a start, the last stamp of a 10 s request would be 10 s into the next run
        assertAsJMeterCounted("long requests, then short ones", runs(names, new int[]{5, 5, 1}, 1100, new long[]{10_000, 100}, true));
        assertAsJMeterCounted("the same, stamped at the start", runs(names, new int[]{5, 5, 1}, 1100, new long[]{10_000, 100}, false));
        // A name that changes with every run: the runs take turns, as engines with rare requests do
        String[] toAndFro = {"laptop", "laptop.office.example", "laptop", "laptop.office.example", "laptop",
                "laptop.office.example", "laptop", "laptop.office.example", "laptop", "laptop.office.example"};
        assertAsJMeterCounted("six short runs", runs(toAndFro, new int[]{3, 3, 3, 3, 3, 3}, 1100, new long[]{100}, false));
        assertAsJMeterCounted("ten short runs", runs(toAndFro, new int[]{3, 2, 3, 1, 3, 3, 5, 3, 3, 4}, 2000, new long[]{100, 250}, false));
    }

    @Test
    void timesThatBeginAtZeroWithMoreRowsThanAreKept() throws IOException {
        Run run = new Run();
        for (int row = 0; row <= 100_000; row++) {
            run.add("Users 1-" + (row % 50 + 1), "GET /a", "OK", row / 50 * 5 / 2, 2, 50);
        }
        assertAsJMeterCounted("times from 0", run);
    }

    @Test
    void aFileWithTheCountOfTheThreadGroupAlone() throws IOException {
        // Without allThreads: more requests at once than any row counts are other groups', not another JMeter's
        Run run = new Run();
        run.threadsColumn = "grpThreads";
        int[] threads = {3, 4, 2};
        for (int group = 1; group <= 3; group++) {
            for (int thread = 1; thread <= threads[group - 1]; thread++) {
                for (int sample = 0; sample < 100; sample++) {
                    run.add("Group" + group + " " + group + "-" + thread, "GET /a", "OK", T0 + thread * 9 + sample * 100, 95, threads[group - 1]);
                }
            }
        }
        ReportData data = fromAFile(run);
        assertAsJMeterCounted("a results file", run, data);
        File runData = tempDir.resolve("group-run-data.jsonl").toFile();
        assertAsJMeterCounted("its run data", run, BaselineReader.read(writtenAsRunData(lastFile, runData)));
    }

    /** What {@code jmeter -g} writes beside the report with {@code webinsight.report.rundata=true}. */
    private static File writtenAsRunData(Path results, File runData) throws IOException {
        JtlParser parser = new JtlParser();
        try (RunDataWriter writer = new RunDataWriter(runData, new RunHeader(RunHeader.TOOL_JMETER, null, "threads"))) {
            parser.setSampleTap(s -> {
                try {
                    writer.sample(s);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
            parser.parse(results.toFile(), "threads");
        }
        return runData;
    }

    @Test
    void anyRunOfOneJvm() throws IOException {
        String[] groups = {"Users", "web-shop", "10.0.0.1:1099-Users", "Set up - Shop"};
        for (int seed = 0; seed < 150; seed++) {
            Random random = new Random(seed);
            int threads = 1 + random.nextInt(8);
            int users = 1 + random.nextInt(60);
            int inGroup1 = 1 + random.nextInt(threads);
            String group = groups[random.nextInt(groups.length)];
            String[] styles = {"%1$s-%2$s", "%1$s %2$s", "%1$s_%2$s", "%1$s", "%2$s", "%1$s-%2$s", "%1$s-eu-1-%2$s"};
            String style = styles[random.nextInt(styles.length)];
            Name name = (thread, sample, r) -> String.format(style, "u" + r.nextInt(users),
                    group + (thread <= inGroup1 ? " 1-" + thread : "s 2-" + (thread - inGroup1)));
            assertAsJMeterCounted("seed " + seed + ", " + style + ", " + group,
                    run(threads, 5 + random.nextInt(10), random.nextInt(3) * 200, name, random));
        }
    }
}
