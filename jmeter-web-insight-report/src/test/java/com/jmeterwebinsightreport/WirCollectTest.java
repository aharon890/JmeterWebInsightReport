package com.jmeterwebinsightreport;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jmeterwebinsightreport.core.model.ReportData;
import com.jmeterwebinsightreport.core.parser.JtlParser;
import com.jmeterwebinsightreport.core.servermetrics.collect.FileSource;
import com.jmeterwebinsightreport.core.servermetrics.collect.ServerMetricsPayload;
import com.jmeterwebinsightreport.core.util.RunIdentity;
import com.jmeterwebinsightreport.report.exporter.ReportRebuild;
import com.jmeterwebinsightreport.report.generator.ReportArtifacts;
import com.jmeterwebinsightreport.report.generator.ReportConfiguration;
import com.jmeterwebinsightreport.report.servermetrics.ServerMetricsPayloadLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The collector end to end over the committed goldens JTL and a {@code file} source — the
 * same inputs the G-series uses, so the payload it writes is the one the report will read.
 */
class WirCollectTest {

    /** Committed and fixed; the goldens are built from it, so it is always there. */
    private static final File PLAIN_JTL = new File("../test-plans/goldens/plain.jtl");

    @TempDir
    Path dir;

    private static final class Streams {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        final ByteArrayOutputStream err = new ByteArrayOutputStream();
        PrintStream outStream() { return new PrintStream(out, true); }
        PrintStream errStream() { return new PrintStream(err, true); }
        String out() { return new String(out.toByteArray(), StandardCharsets.UTF_8); }
        String err() { return new String(err.toByteArray(), StandardCharsets.UTF_8); }
    }

    private static String matrix(long startSeconds, long stepSeconds, int n) {
        StringBuilder values = new StringBuilder();
        for (int i = 0; i < n; i++) {
            if (i > 0) values.append(',');
            values.append('[').append(startSeconds + i * stepSeconds).append(",\"").append(100 + i).append("\"]");
        }
        return "{\"status\":\"success\",\"data\":{\"resultType\":\"matrix\",\"result\":[{\"metric\":{\"pod\":\"a\"},\"values\":["
                + values + "]}]}}";
    }

    /** The file names what is tested; where it is fetched from is the command line's (C8). */
    private File annotations(Path recordings) throws Exception {
        String json = "{\"serverMetrics\":{\"components\":{\"bus\":{\"type\":\"custom\"}},"
                + "\"asserts\":[{\"id\":\"lag\",\"component\":\"bus\",\"query\":\"max(lag)\",\"reduce\":{\"kind\":\"max\"},\"fail\":{\"gt\":800}},"
                + "{\"id\":\"missing\",\"component\":\"bus\",\"query\":\"unrecorded\",\"reduce\":{\"kind\":\"max\"},\"fail\":{\"gt\":1}}]}}";
        Path p = dir.resolve("report-annotations.json");
        Files.write(p, json.getBytes(StandardCharsets.UTF_8));
        return p.toFile();
    }

    /** The collection's flags: a recording, at 1 s. */
    private static String[] collect(String jtl, String annotations, String out, Path recordings, String... more) {
        String[] base = {"--jtl", jtl, "--annotations", annotations, "--out", out,
                "--recording", recordings.toString(), "--step", "1s", "--no-wait"};
        String[] all = new String[base.length + more.length];
        System.arraycopy(base, 0, all, 0, base.length);
        System.arraycopy(more, 0, all, base.length, more.length);
        return all;
    }

    @Test
    void collectsTheRunsWindowFromTheJtlAndWritesAPayloadTheReportWillAccept() throws Exception {
        assertTrue(PLAIN_JTL.isFile(), "the goldens JTL must exist: " + PLAIN_JTL.getAbsolutePath());
        ReportData run = new JtlParser().parse(PLAIN_JTL, WirCollect.DEFAULT_TEST_NAME);
        long start = run.getMetadata().getStartTime().toEpochMilli();
        long end = run.getMetadata().getEndTime().toEpochMilli();

        // A recording that covers the run's window at 1 s — from one second before the window
        // to one after: the JTL's millisecond edges do not fall on whole seconds, and an edge
        // slot is covered by any point within half a step of it.
        Path recordings = dir.resolve("rec");
        Files.createDirectories(recordings);
        int points = (int) ((end - start) / 1000) + 3;
        Files.write(recordings.resolve(FileSource.filenameFor("max(lag)")),
                matrix(start / 1000 - 1, 1, points).getBytes(StandardCharsets.UTF_8));

        File out = dir.resolve("server-metrics.json").toFile();
        Streams s = new Streams();
        int exit = WirCollect.run(collect(PLAIN_JTL.getPath(), annotations(recordings).getPath(), out.getPath(), recordings),
                s.outStream(), s.errStream(), Collections.<String, String>emptyMap());

        // The `missing` KPI's query has no recording → EMPTY → not judgeable. The payload was
        // written, so the exit is 0 (D27): the status is in the file and the report judges it.
        assertEquals(0, exit, s.out() + s.err());
        assertTrue(out.isFile());
        // component/query for a custom series (SF25), and coverage says which window it is of (D28).
        assertTrue(s.out().contains("wir-collect: OK bus/max(lag) coverage=100% of the collected window\n")
                || s.out().contains("wir-collect: OK bus/max(lag) coverage=100% of the collected window\r\n"), s.out());
        assertTrue(s.out().contains("wir-collect: EMPTY bus/unrecorded"), s.out());
        assertTrue(s.out().contains("1 not judgeable (recorded in the payload; the report decides what they mean)"), s.out());

        // And the report accepts it: same runId, because the same name and the same JTL.
        ServerMetricsPayloadLoader.Result loaded = new ServerMetricsPayloadLoader().read(out, RunIdentity.of(run));
        assertNull(loaded.problem());
        ServerMetricsPayload p = loaded.payload();
        assertEquals(start, p.getWindow().getStart());
        assertEquals(end, p.getWindow().getEnd());
        assertNull(p.getWindow().getRampUpEnd());
        assertEquals(1.0, p.find("metrics", "max(lag)").getCoverage());
        assertEquals("metrics", p.getSources().get(0).getId(), "the collection's one source");
        assertEquals("file", p.getSources().get(0).getType());
        assertEquals(16, p.getCollectionId().length());

        // Pretty-printed, so a person can read why a KPI was not judged — and timestamps are
        // whole milliseconds, not a double's 1.7E12.
        JsonNode raw = new ObjectMapper().readTree(out);
        assertEquals(ServerMetricsPayload.SCHEMA, raw.get("schema").asText());
        assertTrue(Files.readAllLines(out.toPath()).size() > 5, "indented");
        String text = new String(Files.readAllBytes(out.toPath()), StandardCharsets.UTF_8);
        assertTrue(text.contains("[ " + (start / 1000 - 1) * 1000 + ", 100.0 ]"), text);
        assertFalse(text.contains("E12"), text);
        // ASCII on the console: these lines are for grep in a CI log, through whatever charset
        // the JVM writes System.out in.
        for (String line : (s.out() + s.err()).split("\n")) {
            assertTrue(line.chars().allMatch(c -> c < 128), "non-ASCII console line: " + line);
        }
    }

    @Test
    void aWrittenPayloadExitsZeroWhateverTheSeriesStatusesAndOnlyAFaultThatWritesNothingExitsOne() throws Exception {
        // D27. The collector cannot know a gate's failsBuild, so it must not decide what a dead
        // source means: it used to exit 2 for any series that was not judgeable, and a Jenkins
        // `sh` step (or any `set -e` script) then stopped before step 3, the only report that
        // gates - an observe-only gate whose source was down broke the build it promised never
        // to break. Now: written means 0, whatever is in it; not written means 1. Nothing else.
        Path recordings = dir.resolve("rec");
        Files.createDirectories(recordings);
        // An unreadable recording is FAILED (the source answered nothing usable), and the second
        // query has no recording at all, so it is EMPTY. Neither is judgeable.
        Files.write(recordings.resolve(FileSource.filenameFor("max(lag)")),
                "this is not a query_range response".getBytes(StandardCharsets.UTF_8));
        File annotations = annotations(recordings);

        File out = dir.resolve("server-metrics.json").toFile();
        Streams s = new Streams();
        int exit = WirCollect.run(collect(PLAIN_JTL.getPath(), annotations.getPath(), out.getPath(), recordings),
                s.outStream(), s.errStream(), Collections.<String, String>emptyMap());
        assertEquals(0, exit, "nothing judgeable, but the payload was written: " + s.out() + s.err());
        assertTrue(s.out().contains("wir-collect: FAILED bus/max(lag)"), s.out());
        assertTrue(s.out().contains("wir-collect: EMPTY bus/unrecorded"), s.out());
        assertTrue(s.out().contains("2 not judgeable"), s.out());
        ServerMetricsPayload written = new ServerMetricsPayloadLoader()
                .read(out, RunIdentity.of(new JtlParser().parse(PLAIN_JTL, WirCollect.DEFAULT_TEST_NAME))).payload();
        assertEquals("FAILED", written.find("metrics", "max(lag)").collectionStatus().wireName(), "the payload records it");
        assertEquals("EMPTY", written.find("metrics", "unrecorded").collectionStatus().wireName());

        // The faults that write nothing still exit 1, and leave no payload behind.
        // An --env the file does not declare (Collector.CollectionException):
        File noEnv = dir.resolve("no-env.json").toFile();
        s = new Streams();
        assertEquals(1, WirCollect.run(collect(PLAIN_JTL.getPath(), annotations.getPath(), noEnv.getPath(), recordings,
                "--env", "PROD"), s.outStream(), s.errStream(), Collections.<String, String>emptyMap()), s.err());
        assertTrue(s.err().contains("environment 'PROD' is not declared"), s.err());
        assertFalse(noEnv.exists());
        // An --out that cannot be written (its parent is a file):
        Path blocker = dir.resolve("blocker");
        Files.write(blocker, new byte[0]);
        File unwritable = blocker.resolve("server-metrics.json").toFile();
        s = new Streams();
        assertEquals(1, WirCollect.run(collect(PLAIN_JTL.getPath(), annotations.getPath(), unwritable.getPath(), recordings),
                s.outStream(), s.errStream(), Collections.<String, String>emptyMap()), s.out() + s.err());
        assertTrue(s.err().contains("the payload could not be written"), s.err());
    }

    @Test
    void helpPrintsThePlainJavaCommandForAMachineWithOnlyTheReleasedJar() {
        // M8-02: a user may have only the JAR. With neither wrapper script they need the java -cp
        // line, and it is not java -jar - Jackson and slf4j come from JMeter's lib/.
        for (String flag : new String[] {"--help", "-h"}) {
            Streams s = new Streams();
            assertEquals(0, WirCollect.run(new String[] {flag}, s.outStream(), s.errStream(),
                    Collections.<String, String>emptyMap()), s.err());
            assertEquals("", s.err(), "help is an answer, not an error");
            String help = s.out();
            assertTrue(help.startsWith(WirCollect.USAGE), help);
            // Decision 13: one line for every OS - the JAR's launcher finds JMeter's lib/ itself.
            assertTrue(help.contains("java -jar <JMETER_HOME>/lib/ext/" + WirCollect.JAR_PLACEHOLDER
                    + " --jtl results.jtl"), help);
            assertTrue(help.contains("0  the payload was written, whatever each series' status"), help);
            assertTrue(help.contains("1  nothing was written"), help);
            // A failed source is the server side's: failonerror, the client's switch, never decides it (F-386).
            assertTrue(help.contains("(webinsight.report.server.failonerror)"), help);
            // The help cannot drift from the parser: every option it accepts is listed.
            for (String option : WirCollect.OPTIONS) {
                assertTrue(help.contains("  --" + option + " "), "--" + option + " is not in --help");
            }
            for (String line : help.split("\r?\n")) {
                assertTrue(line.chars().allMatch(c -> c < 128), "non-ASCII help line: " + line);
                assertFalse(line.matches("\\s*2\\s{2}.*"), "there is no exit 2 any more: " + line);
            }
        }
        // The class name the line prints is the class that runs.
        assertEquals(WirCollect.class.getName(), WirCollect.MAIN_CLASS);
        // Loaded from target/classes here, so the placeholder; from lib/ext, the JAR's own name.
        assertEquals(WirCollect.JAR_PLACEHOLDER, WirCollect.pluginJarName());
        assertTrue(WirCollect.help("jmeter-web-insight-report-3.1.17.jar")
                .contains("java -jar <JMETER_HOME>/lib/ext/jmeter-web-insight-report-3.1.17.jar --jtl"));

        // A usage error points at it.
        Streams s = new Streams();
        assertEquals(1, WirCollect.run(new String[] {"--jtl"}, s.outStream(), s.errStream(),
                Collections.<String, String>emptyMap()));
        assertTrue(s.err().contains(WirCollect.MORE), s.err());
    }

    @Test
    void helpIsAnOptionNeverAnOptionsValueSoATestNameThatReadsLikeHelpStillCollects() throws Exception {
        // review:W. --help and -h were matched anywhere in argv, so `--test-name -h` printed the
        // help and exited 0 with no payload written. 0 means "the payload was written" (D27), so
        // under set -e step 3 then ran without one.
        ReportData run = new JtlParser().parse(PLAIN_JTL, "-h");
        long start = run.getMetadata().getStartTime().toEpochMilli();
        long end = run.getMetadata().getEndTime().toEpochMilli();
        Path recordings = dir.resolve("rec");
        Files.createDirectories(recordings);
        Files.write(recordings.resolve(FileSource.filenameFor("max(lag)")),
                matrix(start / 1000 - 1, 1, (int) ((end - start) / 1000) + 3).getBytes(StandardCharsets.UTF_8));
        File annotations = annotations(recordings);

        for (String help : new String[] {"-h", "--help"}) {
            File out = dir.resolve("sm" + help + ".json").toFile();
            Streams s = new Streams();
            int exit = WirCollect.run(collect(PLAIN_JTL.getPath(), annotations.getPath(), out.getPath(), recordings,
                    "--test-name", help), s.outStream(), s.errStream(), Collections.<String, String>emptyMap());
            assertEquals(0, exit, s.out() + s.err());
            assertFalse(s.out().startsWith(WirCollect.USAGE), "--test-name " + help + " printed the help: " + s.out());
            assertTrue(out.isFile(), "--test-name " + help + " is a test name, and the payload is written");
            ServerMetricsPayloadLoader.Result loaded = new ServerMetricsPayloadLoader().read(out,
                    RunIdentity.of(new JtlParser().parse(PLAIN_JTL, help)));
            assertNull(loaded.problem(), "the run is named " + help);
        }

        // Wherever an option can stand it is still the help: first, last, after a value, after
        // --no-wait (which takes none), after an inline value, and after an unknown option.
        String[][] asks = {
            {"--help"}, {"-h"}, {"--jtl", "a", "-h"}, {"--test-name", "x", "--help"}, {"--no-wait", "-h"},
            {"--test-name=-h", "--help"}, {"--bogus", "--help"}, {"--test-name", "-h", "--help"}};
        for (String[] args : asks) {
            assertTrue(WirCollect.asksForHelp(args), String.join(" ", args));
        }
        // ...and never as a value, inline or not.
        String[][] values = {
            {"--test-name", "-h"}, {"--out", "--help"}, {"--test-name=--help"},
            {"--jtl", "a", "--annotations", "-h", "--out", "--help"}};
        for (String[] args : values) {
            assertFalse(WirCollect.asksForHelp(args), String.join(" ", args));
        }
        // The parser reads the same position as a value - one rule for both.
        assertEquals("--help", WirCollect.parseArgs(new String[] {"--jtl", "a", "--annotations", "-h",
                "--out", "--help", "--recording", "r"}).get("out"));
    }

    @Test
    void findingsAndErrorsReachTheConsoleAsAsciiNotOnlyTheHelp() throws Exception {
        // review:W. The class says console lines are ASCII, and only --help was: a finding is the
        // mapper's sentence, written for the UTF-8 page, and its em dash reached a Git Bash log as
        // U+FFFD ("reduce.kind 'maxx' is not a reducer ? valid here").
        Path recordings = dir.resolve("rec");
        Files.createDirectories(recordings);
        String json = "{\"serverMetrics\":{\"components\":{\"bus\":{\"type\":\"custom\"}},"
                + "\"asserts\":[{\"id\":\"typo\",\"component\":\"bus\",\"query\":\"max(lag)\",\"reduce\":{\"kind\":\"maxx\"},\"fail\":{\"gt\":1}},"
                + "{\"id\":\"lag\",\"component\":\"bus\",\"query\":\"max(lag)\",\"reduce\":{\"kind\":\"max\"},\"fail\":{\"gt\":1}}]}}";
        Path annotations = dir.resolve("typo.json");
        Files.write(annotations, json.getBytes(StandardCharsets.UTF_8));

        File out = dir.resolve("sm.json").toFile();
        Streams s = new Streams();
        WirCollect.run(collect(PLAIN_JTL.getPath(), annotations.toString(), out.getPath(), recordings),
                s.outStream(), s.errStream(), Collections.<String, String>emptyMap());
        assertTrue(s.err().contains("wir-collect: assertion 'typo': reduce.kind 'maxx' is not a reducer - "), s.err());
        for (String line : (s.out() + s.err()).split("\r?\n")) {
            assertTrue(line.chars().allMatch(c -> c < 128), "non-ASCII console line: " + line);
        }

        // The typography has an ASCII spelling; anything else is its Java escape, which says exactly
        // what was there - a label value in a query, a path - and still greps.
        assertEquals("a - b - c -> d => e >= f <= g ... 'h' \"i\" j | k",
                ConsoleText.ascii("a — b – c → d ⇒ e ≥ f ≤ g … ‘h’ “i” j · k"));
        assertEquals("pod=\"caf\\u00e9\" \\ud83d\\ude00", ConsoleText.ascii("pod=\"café\" 😀"));
        String plain = "wir-collect: OK rec up coverage=100%";
        assertTrue(plain == ConsoleText.ascii(plain), "ASCII text is returned as it is");
    }

    @Test
    void aControlCharacterIsEscapedSoOneOutcomeStaysOneLine() {
        // SF25. ascii() passed everything below 128 through, so a multi-line PromQL query - the U7
        // trim leaves its inside alone - printed a raw line break and split one outcome across two
        // lines of a console that promises one line per outcome. Spelled by code point: a literal
        // here would be the very character under test.
        char tab = (char) 9, lf = (char) 10, cr = (char) 13, bell = (char) 7, del = (char) 127;
        String backslash = String.valueOf((char) 92);
        assertEquals("sum by (pod)" + backslash + "n  (rate(x[1m]))" + backslash + "t" + backslash + "r",
                ConsoleText.ascii("sum by (pod)" + lf + "  (rate(x[1m]))" + tab + cr));
        assertEquals("a" + backslash + "u0007b" + backslash + "u007f", ConsoleText.ascii("a" + bell + "b" + del));
        for (int c = 0; c < 0x20; c++) {
            String once = ConsoleText.ascii(String.valueOf((char) c));
            assertTrue(once.chars().allMatch(ch -> ch >= 0x20 && ch < 0x7f), "U+" + Integer.toHexString(c) + " -> " + once);
        }
    }

    @Test
    void twoComponentsAskingOneQueryPrintTwoLinesACiLogCanTellApart() throws Exception {
        // SF25. A custom series was named by its bare query, so E26's kafka and db - which share
        // "lag" and "cpu" - printed "OK lag" twice; catalogue lines already said component/metric.
        // A series is a component's and a query's (the payload keys it so), and the line now says both.
        Path recordings = dir.resolve("rec");
        Files.createDirectories(recordings);
        Path two = dir.resolve("two.json");
        Files.write(two, ("{\"serverMetrics\":{\"components\":{\"kafka\":{\"type\":\"custom\"},\"db\":{\"type\":\"custom\"}},"
                + "\"asserts\":[{\"id\":\"k\",\"component\":\"kafka\",\"query\":\"lag\",\"reduce\":{\"kind\":\"max\"},\"fail\":{\"gt\":1}},"
                + "{\"id\":\"d\",\"component\":\"db\",\"query\":\"lag\",\"reduce\":{\"kind\":\"max\"},\"fail\":{\"gt\":1}}]}}")
                .getBytes(StandardCharsets.UTF_8));
        Streams s = new Streams();
        assertEquals(0, WirCollect.run(collect(PLAIN_JTL.getPath(), two.toString(), dir.resolve("two-out.json").toString(),
                recordings), s.outStream(), s.errStream(), Collections.<String, String>emptyMap()), s.out() + s.err());
        assertTrue(s.out().contains("wir-collect: EMPTY kafka/lag"), s.out());
        assertTrue(s.out().contains("wir-collect: EMPTY db/lag"), s.out());
        assertFalse(s.out().contains("wir-collect: EMPTY lag"), s.out());
    }

    /** A no-break space, by code point: a literal one would be invisible in this file too. */
    private static final String NBSP = String.valueOf((char) 0x00a0);

    /** What {@link ConsoleText#ascii} prints for it: a backslash, then u00a0. */
    private static final String NBSP_ESCAPED = (char) 92 + "u00a0";

    private static final String PADDING_WARNING = "the query has an invisible character at its start (U+00A0)"
            + " that is not trimmed like a plain space, so no series will match it - delete it";

    @Test
    void aQueryPaddedWithAnInvisibleCharacterIsVisibleOnTheConsoleAndSaysWhyItMatchedNothing() throws Exception {
        // SF1 review. The no-break space was printed as a plain space, so the EMPTY line read
        // exactly like the padding a query is now trimmed of, and the console - the one read right
        // after the query is written - did not say why: the warning reached only step 3.
        Path recordings = dir.resolve("rec");
        Files.createDirectories(recordings);
        Path written = dir.resolve("nbsp.json");
        Files.write(written, ("{\"serverMetrics\":{\"components\":{\"bus\":{\"type\":\"custom\"}},"
                + "\"asserts\":[{\"id\":\"lag\",\"component\":\"bus\",\"query\":\"" + NBSP + "lag\","
                + "\"reduce\":{\"kind\":\"max\"},\"fail\":{\"gt\":100}}]}}").getBytes(StandardCharsets.UTF_8));
        Streams s = new Streams();
        assertEquals(0, WirCollect.run(collect(PLAIN_JTL.getPath(), written.toString(),
                dir.resolve("nbsp-out.json").toString(), recordings), s.outStream(), s.errStream(),
                Collections.<String, String>emptyMap()), s.out() + s.err());
        assertTrue(s.out().contains("wir-collect: EMPTY bus/" + NBSP_ESCAPED + "lag"), s.out());
        assertTrue(s.out().contains("wir-collect: WARNING bus/" + NBSP_ESCAPED + "lag: " + PADDING_WARNING), s.out());
        assertFalse(s.out().contains("interpolates"), "the file wrote it, so no value is blamed: " + s.out());

        // The same character arriving through ${env.*}: every check on the file passes (it wrote
        // "${env.q}"), so the collector is the one place that can say it - and says where it is.
        Path viaEnv = dir.resolve("nbsp-env.json");
        Files.write(viaEnv, ("{\"serverMetrics\":{\"environments\":{\"dev\":{\"vars\":{\"q\":\"" + NBSP + "lag\"}}},"
                + "\"defaultEnv\":\"dev\",\"components\":{\"bus\":{\"type\":\"custom\"}},"
                + "\"asserts\":[{\"id\":\"lag\",\"component\":\"bus\",\"query\":\"${env.q}\","
                + "\"reduce\":{\"kind\":\"max\"},\"fail\":{\"gt\":100}}]}}").getBytes(StandardCharsets.UTF_8));
        s = new Streams();
        assertEquals(0, WirCollect.run(collect(PLAIN_JTL.getPath(), viaEnv.toString(),
                dir.resolve("nbsp-env-out.json").toString(), recordings), s.outStream(), s.errStream(),
                Collections.<String, String>emptyMap()), s.out() + s.err());
        assertTrue(s.out().contains("wir-collect: WARNING bus/" + NBSP_ESCAPED + "lag: " + PADDING_WARNING
                + " (it comes from a value ${env.q} interpolates)"), s.out());

        // A plain query says nothing of the kind.
        s = new Streams();
        WirCollect.run(collect(PLAIN_JTL.getPath(), annotations(recordings).getPath(),
                dir.resolve("plain-out.json").toString(), recordings), s.outStream(), s.errStream(),
                Collections.<String, String>emptyMap());
        assertFalse(s.out().contains("WARNING"), s.out());
        assertEquals(NBSP_ESCAPED + "lag", ConsoleText.ascii(NBSP + "lag"), "a no-break space is shown, not spelt as a space");
    }

    @Test
    void aPaddedQueryWhoseSeriesCameBackGetsNoPaddingWarning() throws Exception {
        // F8 review. A source whose name carries the same character returns the series for the
        // text as written - a CSV cell padded the same way, a recording keyed by it, or a visible
        // character that ends in a variation selector, as an emoji does - and the line above it
        // said OK. "No series will match it - delete it" beside that was false, and following it
        // would have broken the match. The warning explains a series that returned no points.
        ReportData run = new JtlParser().parse(PLAIN_JTL, WirCollect.DEFAULT_TEST_NAME);
        long start = run.getMetadata().getStartTime().toEpochMilli();
        long end = run.getMetadata().getEndTime().toEpochMilli();
        Path recordings = dir.resolve("rec-padded");
        Files.createDirectories(recordings);
        Files.write(recordings.resolve(FileSource.filenameFor(NBSP + "lag")),
                matrix(start / 1000 - 1, 1, (int) ((end - start) / 1000) + 3).getBytes(StandardCharsets.UTF_8));
        Path written = dir.resolve("nbsp-matched.json");
        Files.write(written, ("{\"serverMetrics\":{\"components\":{\"bus\":{\"type\":\"custom\"}},"
                + "\"asserts\":[{\"id\":\"lag\",\"component\":\"bus\",\"query\":\"" + NBSP + "lag\","
                + "\"reduce\":{\"kind\":\"max\"},\"fail\":{\"gt\":100}}]}}").getBytes(StandardCharsets.UTF_8));
        Streams s = new Streams();
        assertEquals(0, WirCollect.run(collect(PLAIN_JTL.getPath(), written.toString(),
                dir.resolve("nbsp-matched-out.json").toString(), recordings), s.outStream(), s.errStream(),
                Collections.<String, String>emptyMap()), s.out() + s.err());
        assertTrue(s.out().contains("wir-collect: OK bus/" + NBSP_ESCAPED + "lag coverage=100%"), s.out());
        assertFalse(s.out().contains("WARNING"), s.out());
    }

    @Test
    void aPayloadWithNoSeriesBecauseEveryAssertIsDisabledDoesNotBlameTheCatalogue() throws Exception {
        // SF6 review. The empty-payload clause blamed "the declared components' catalogue metrics"
        // on a file with one custom component and its only assert disabled: no catalogue component
        // existed, and nothing was asked for.
        Path recordings = dir.resolve("rec");
        Files.createDirectories(recordings);
        Path disabled = dir.resolve("disabled.json");
        Files.write(disabled, ("{\"serverMetrics\":{\"components\":{\"db\":{\"type\":\"custom\"}},"
                + "\"asserts\":[{\"id\":\"lag\",\"component\":\"db\",\"query\":\"lag\",\"enabled\":false,"
                + "\"reduce\":{\"kind\":\"max\"},\"fail\":{\"gt\":100}}]}}").getBytes(StandardCharsets.UTF_8));
        Streams s = new Streams();
        assertEquals(0, WirCollect.run(collect(PLAIN_JTL.getPath(), disabled.toString(),
                dir.resolve("disabled-out.json").toString(), recordings), s.outStream(), s.errStream(),
                Collections.<String, String>emptyMap()), s.out() + s.err());
        assertTrue(s.out().contains("0 series, 0 not judgeable - no enabled server assert has a query to collect,"
                + " so nothing was asked for"), s.out());
        assertFalse(s.out().contains("catalogue metrics"), s.out());
    }

    @Test
    void aDifferentTestNameIsADifferentRunAndTheReportRefusesThePayload() throws Exception {
        Path recordings = dir.resolve("rec");
        Files.createDirectories(recordings);
        File out = dir.resolve("sm.json").toFile();
        Streams s = new Streams();
        WirCollect.run(collect(PLAIN_JTL.getPath(), annotations(recordings).getPath(), out.getPath(), recordings,
                "--test-name", "Checkout", "--rampup", "5000"),
                s.outStream(), s.errStream(), Collections.<String, String>emptyMap());

        ReportData underDefaultName = new JtlParser().parse(PLAIN_JTL, WirCollect.DEFAULT_TEST_NAME);
        ServerMetricsPayloadLoader.Result loaded = new ServerMetricsPayloadLoader().read(out, RunIdentity.of(underDefaultName));
        assertNull(loaded.payload(), "RunIdentity hashes the test name; --test-name must match the report title");
        assertTrue(loaded.problem().contains("belongs to run"), loaded.problem());

        ReportData underCheckout = new JtlParser().parse(PLAIN_JTL, "Checkout");
        ServerMetricsPayloadLoader.Result matched = new ServerMetricsPayloadLoader().read(out, RunIdentity.of(underCheckout));
        assertNull(matched.problem());
        assertEquals(underCheckout.getMetadata().getStartTime().toEpochMilli() + 5000,
                (long) matched.payload().getWindow().getRampUpEnd());
    }

    @Test
    void aRampUpThatSwallowsTheWholeRunIsAUsageErrorNotAPayloadThatJudgesNothing() throws Exception {
        // L9-5. --rampup at or beyond the run's length left an empty judged window: every KPI
        // NO_VALUE, not a config error, so the report exited 0 having judged nothing. The usual
        // cause is a unit mix-up, and the message has to say which unit is meant.
        ReportData run = new JtlParser().parse(PLAIN_JTL, WirCollect.DEFAULT_TEST_NAME);
        long runMillis = run.getMetadata().getEndTime().toEpochMilli() - run.getMetadata().getStartTime().toEpochMilli();
        Path recordings = dir.resolve("rec");
        Files.createDirectories(recordings);
        File annotations = annotations(recordings);

        for (long rampUp : new long[] {runMillis, runMillis + 1, 600_000}) {
            File out = dir.resolve("sm-" + rampUp + ".json").toFile();
            Streams s = new Streams();
            int exit = WirCollect.run(collect(PLAIN_JTL.getPath(), annotations.getPath(), out.getPath(), recordings,
                    "--rampup", String.valueOf(rampUp)), s.outStream(), s.errStream(), Collections.<String, String>emptyMap());
            assertEquals(1, exit, "--rampup " + rampUp + " of a " + runMillis + " ms run: " + s.out() + s.err());
            assertTrue(s.err().contains("--rampup " + rampUp + " ms is at or beyond the end of the run"), s.err());
            assertTrue(s.err().contains("MILLISECONDS"), "the unit is the usual mistake: " + s.err());
            assertTrue(s.err().contains("usage:"), s.err());
            assertFalse(out.exists(), "a usage error writes no payload");
        }

        // One millisecond short of the run is still a window - a single instant - and is collected.
        File out = dir.resolve("sm-ok.json").toFile();
        Streams s = new Streams();
        WirCollect.run(collect(PLAIN_JTL.getPath(), annotations.getPath(), out.getPath(), recordings,
                "--rampup", String.valueOf(runMillis - 1)), s.outStream(), s.errStream(), Collections.<String, String>emptyMap());
        assertTrue(out.isFile(), s.out() + s.err());

        // A negative ramp-up used to be read as none, which judged the ramp-up the author asked
        // to exclude.
        IllegalArgumentException negative = assertThrows(IllegalArgumentException.class, () -> WirCollect.parseArgs(
                new String[] {"--jtl", "a", "--annotations", "b", "--out", "c", "--recording", "r", "--rampup", "-5000"}));
        assertTrue(negative.getMessage().contains("0 or more"), negative.getMessage());
    }

    @Test
    void aFileWithCatalogueComponentsAndNoAssertYetIsCollectedSoThePickerHasThisRunsValues() throws Exception {
        // SF6 / D1. "+ Add your first component", save, collect, then pick metrics with real values:
        // the collect step exited 1 on a file with components and no asserts ("declares no
        // serverMetrics.asserts"), so the loop stopped at step 2 and the picker said "no data" for
        // everything until an assert was written blind. The one input whose exit code moved (D27:
        // 0 whenever the payload was written). E27's committed CSV over the goldens JTL, as E27 is
        // collected (test-plans/server-catalogue/README.md).
        File csv = new File("../test-plans/server-catalogue/e27-metrics.csv");
        assertTrue(csv.isFile(), csv.getAbsolutePath());
        Path componentsOnly = dir.resolve("components-only.json");
        Files.write(componentsOnly, ("{\"serverMetrics\":{\"components\":{"
                + "\"orders-db\":{\"type\":\"postgres\",\"description\":\"Orders DB\"},"
                + "\"events\":{\"type\":\"kafka\",\"description\":\"Event bus\"}},\"asserts\":[]}}")
                .getBytes(StandardCharsets.UTF_8));
        File out = dir.resolve("server-metrics.json").toFile();
        Streams s = new Streams();
        int exit = WirCollect.run(new String[] {"--jtl", PLAIN_JTL.getPath(), "--annotations", componentsOnly.toString(),
                "--out", out.getPath(), "--csv", csv.getPath(), "--step", "1s", "--no-wait"},
                s.outStream(), s.errStream(), Collections.<String, String>emptyMap());
        assertEquals(0, exit, s.out() + s.err());

        ServerMetricsPayload p = new ServerMetricsPayloadLoader()
                .read(out, RunIdentity.of(new JtlParser().parse(PLAIN_JTL, WirCollect.DEFAULT_TEST_NAME))).payload();
        assertNotNull(p, "the report accepts it as this run's");
        java.util.Set<String> collected = new java.util.TreeSet<>();
        for (ServerMetricsPayload.SeriesRecord series : p.getSeries()) {
            assertNotNull(series.getMetric(), "every series is a catalogue metric: " + series.getQuery());
            assertEquals("OK", series.getStatus(), series.getComponent() + "/" + series.getMetric());
            collected.add(series.getComponent() + "/" + series.getMetric());
        }
        // Every catalogue metric the CSV carries, of both components - nothing else is asked for.
        assertEquals(new java.util.TreeSet<>(java.util.Arrays.asList(
                "events/brokers", "events/consumer.lag.max", "events/messages.in.rate",
                "orders-db/cache.hit.pct", "orders-db/connections.used.pct", "orders-db/database.size.growth",
                "orders-db/deadlocks", "orders-db/transaction.longest.seconds", "orders-db/up")), collected);
        assertTrue(s.out().contains("wir-collect: OK orders-db/up"), s.out());
        assertTrue(s.out().contains(p.getSeries().size() + " series, 0 not judgeable"), s.out());

        // A source holding none of them still writes the payload - and says so.
        Path otherCsv = dir.resolve("unrelated.csv");
        Files.write(otherCsv, "time,component,metric,instance,value\n1700000000000,billing,x,,1\n"
                .getBytes(StandardCharsets.UTF_8));
        s = new Streams();
        assertEquals(0, WirCollect.run(new String[] {"--jtl", PLAIN_JTL.getPath(), "--annotations", componentsOnly.toString(),
                "--out", dir.resolve("empty.json").toString(), "--csv", otherCsv.toString(), "--step", "1s", "--no-wait"},
                s.outStream(), s.errStream(), Collections.<String, String>emptyMap()), s.out() + s.err());
        assertTrue(s.out().contains("0 series, 0 not judgeable - the source returned none of the declared"
                + " components' catalogue metrics"), s.out());

        // A custom component alone has no catalogue, so nothing to ask for: still exit 1.
        Path customOnly = dir.resolve("custom-only.json");
        Files.write(customOnly, "{\"serverMetrics\":{\"components\":{\"bus\":{\"type\":\"custom\"}},\"asserts\":[]}}"
                .getBytes(StandardCharsets.UTF_8));
        s = new Streams();
        File none = dir.resolve("none.json").toFile();
        assertEquals(1, WirCollect.run(new String[] {"--jtl", PLAIN_JTL.getPath(), "--annotations", customOnly.toString(),
                "--out", none.getPath(), "--csv", csv.getPath(), "--step", "1s", "--no-wait"},
                s.outStream(), s.errStream(), Collections.<String, String>emptyMap()), s.out());
        assertTrue(s.err().contains("declares no serverMetrics.asserts and no component of a catalogue type"), s.err());
        assertFalse(none.exists(), "nothing written");
    }

    @Test
    void aCsvWrittenWithTheQueryAsTheFileWritesItIsFoundWhenTheQueryInterpolates() throws Exception {
        // N5 (real-backend review, 2026-10-27). The NEXT line, serverData.series[] and the page's CSV template
        // name a custom series by its query as the file writes it - ${env.app} and all - and the docs say to
        // write it exactly so; the CSV was looked up by the resolved text only, so a CSV written as WIR says
        // read NO_MATCH.
        ReportData run = new JtlParser().parse(PLAIN_JTL, WirCollect.DEFAULT_TEST_NAME);
        long start = run.getMetadata().getStartTime().toEpochMilli() / 1000 * 1000;
        long end = run.getMetadata().getEndTime().toEpochMilli();
        StringBuilder rows = new StringBuilder("time,component,metric,instance,value\n");
        for (long t = start - 1000; t <= end + 1000; t += 1000) {
            rows.append(t).append(",bus,\"up{app=\"\"${env.app}\"\"}\",,1\n");
        }
        Path csv = dir.resolve("as-written.csv");
        Files.write(csv, rows.toString().getBytes(StandardCharsets.UTF_8));
        Path file = dir.resolve("interpolated.json");
        Files.write(file, ("{\"serverMetrics\":{\"environments\":{\"dev\":{\"vars\":{\"app\":\"catalog\"}}},"
                + "\"defaultEnv\":\"dev\",\"components\":{\"bus\":{\"type\":\"custom\"}},"
                + "\"asserts\":[{\"id\":\"up\",\"component\":\"bus\",\"query\":\"up{app=\\\"${env.app}\\\"}\","
                + "\"reduce\":{\"kind\":\"min\"},\"fail\":{\"lt\":1}}]}}").getBytes(StandardCharsets.UTF_8));
        File out = dir.resolve("interpolated-out.json").toFile();
        Streams s = new Streams();
        assertEquals(0, WirCollect.run(new String[] {"--jtl", PLAIN_JTL.getPath(), "--annotations", file.toString(),
                "--out", out.getPath(), "--csv", csv.toString(), "--step", "1s", "--no-wait"},
                s.outStream(), s.errStream(), Collections.<String, String>emptyMap()), s.out() + s.err());
        ServerMetricsPayload p = new ServerMetricsPayloadLoader()
                .read(out, RunIdentity.of(run)).payload();
        assertNotNull(p, s.out());
        assertEquals(1, p.getSeries().size(), s.out());
        assertEquals("OK", p.getSeries().get(0).getStatus(), s.out());
        assertFalse(s.out().contains("not asked for"), "the rows were asked for, by the file's own text: " + s.out());
    }

    @Test
    void fromNamesTheToolACsvWasExportedFromAndGoesWithCsvOnly() throws Exception {
        String[] base = {"--jtl", "a", "--annotations", "b", "--out", "c"};
        // Only a CSV has a metric column to read by another tool's names.
        IllegalArgumentException withoutCsv = assertThrows(IllegalArgumentException.class, () -> WirCollect.parseArgs(
                concat(base, new String[] {"--recording", "r", "--from", "datadog"})));
        assertEquals("--from goes with --csv", withoutCsv.getMessage());
        assertEquals("--from goes with --csv", assertThrows(IllegalArgumentException.class, () -> WirCollect.parseArgs(
                concat(base, new String[] {"--prometheus-url", "https://p/api/v1", "--from", "otel"}))).getMessage());
        // A tool the catalogue does not name is refused with the four it does.
        IllegalArgumentException unknown = assertThrows(IllegalArgumentException.class, () -> WirCollect.parseArgs(
                concat(base, new String[] {"--csv", "m.csv", "--from", "grafana"})));
        assertEquals("--from 'grafana' is not a tool the catalogue names - one of telegraf, datadog, otel, cloudwatch",
                unknown.getMessage());
        assertTrue(assertThrows(IllegalArgumentException.class, () -> WirCollect.parseArgs(
                concat(base, new String[] {"--csv", "m.csv", "--from="}))).getMessage()
                .startsWith("--from needs a tool - one of telegraf, datadog, otel, cloudwatch"));
        // A usage error, exit 1, through run() as well.
        Streams s = new Streams();
        assertEquals(1, WirCollect.run(concat(base, new String[] {"--recording", "r", "--from", "datadog"}),
                s.outStream(), s.errStream(), Collections.<String, String>emptyMap()));
        assertTrue(s.err().contains("wir-collect: --from goes with --csv"), s.err());
        assertTrue(s.err().contains("usage:"), s.err());

        // ...and a good one reaches the source, case aside: the tool is written as the catalogue names it.
        for (String tool : new String[] {"datadog", "Datadog", " datadog "}) {
            assertEquals("datadog", WirCollect.collectionSource(WirCollect.parseArgs(
                    concat(base, new String[] {"--csv", "m.csv", "--from", tool}))).fromTool(), tool);
        }
        assertNull(WirCollect.collectionSource(WirCollect.parseArgs(concat(base, new String[] {"--csv", "m.csv"})))
                .fromTool(), "no --from: the file holds the catalogue's own names");

        // --help says what it does.
        s = new Streams();
        WirCollect.run(new String[] {"--help"}, s.outStream(), s.errStream(), Collections.<String, String>emptyMap());
        assertTrue(s.out().contains("  --from TOOL "), s.out());
        assertTrue(s.out().contains("converted to the catalogue's unit"), s.out());
        assertTrue(WirCollect.USAGE.contains("--csv FILE [--from TOOL]"), WirCollect.USAGE);
    }

    @Test
    void aCsvCollectedFromAToolsExportSaysSoInThePayloadAndTheReportReadsIt() throws Exception {
        // E27's CSV holds the catalogue's own names, so under --from datadog every series is read
        // under our name (the escape hatch) and none is read as Datadog's: the payload records the
        // tool on the source, and no series carries a readAs.
        File csv = new File("../test-plans/server-catalogue/e27-metrics.csv");
        Path componentsOnly = dir.resolve("components-only.json");
        Files.write(componentsOnly, ("{\"serverMetrics\":{\"components\":{"
                + "\"orders-db\":{\"type\":\"postgres\"}},\"asserts\":[]}}").getBytes(StandardCharsets.UTF_8));
        File out = dir.resolve("from.json").toFile();
        Streams s = new Streams();
        assertEquals(0, WirCollect.run(new String[] {"--jtl", PLAIN_JTL.getPath(), "--annotations", componentsOnly.toString(),
                "--out", out.getPath(), "--csv", csv.getPath(), "--from", "datadog", "--step", "1s", "--no-wait"},
                s.outStream(), s.errStream(), Collections.<String, String>emptyMap()), s.out() + s.err());

        ServerMetricsPayload p = new ServerMetricsPayloadLoader()
                .read(out, RunIdentity.of(new JtlParser().parse(PLAIN_JTL, WirCollect.DEFAULT_TEST_NAME))).payload();
        assertNotNull(p);
        assertEquals("datadog", p.getSources().get(0).getFrom());
        assertFalse(p.getSeries().isEmpty());
        for (ServerMetricsPayload.SeriesRecord series : p.getSeries()) {
            assertNull(series.getReadAs(), series.getMetric());
        }
        String text = new String(Files.readAllBytes(out.toPath()), StandardCharsets.UTF_8);
        assertTrue(text.contains("\"from\" : \"datadog\""), text);

        // Without it, the payload has no such key at all.
        File plain = dir.resolve("plain.json").toFile();
        assertEquals(0, WirCollect.run(new String[] {"--jtl", PLAIN_JTL.getPath(), "--annotations", componentsOnly.toString(),
                "--out", plain.getPath(), "--csv", csv.getPath(), "--step", "1s", "--no-wait"},
                new Streams().outStream(), new Streams().errStream(), Collections.<String, String>emptyMap()));
        assertFalse(new String(Files.readAllBytes(plain.toPath()), StandardCharsets.UTF_8).contains("\"from\""));
    }

    @Test
    void underFromTheBlankRowsAreCountedUnderTheToolsNameAndNotAdvisedAsACoarserStep() throws Exception {
        // A --from series is read under the tool's name; the blank-row count asked our name, found
        // no rows, and a half-blank 15 s export was told "pass --step 30s" - a coarser step reads
        // half-missing data as covered, the advice the blank-row line exists to replace.
        ReportData run = new JtlParser().parse(PLAIN_JTL, WirCollect.DEFAULT_TEST_NAME);
        long start = run.getMetadata().getStartTime().toEpochMilli();
        long end = run.getMetadata().getEndTime().toEpochMilli();
        StringBuilder csv = new StringBuilder("time,component,metric,instance,value\n");
        int i = 0;
        for (long t = start - 15_000; t <= end + 15_000; t += 15_000, i++) {
            csv.append(t).append(",cache,redis.blocked_clients,,").append(i % 2 == 0 ? "3" : "").append('\n');
        }
        Path file = dir.resolve("telegraf.csv");
        Files.write(file, csv.toString().getBytes(StandardCharsets.UTF_8));
        Path annotations = dir.resolve("redis.json");
        Files.write(annotations, ("{\"serverMetrics\":{\"components\":{\"cache\":{\"type\":\"redis\"}},\"asserts\":["
                + "{\"id\":\"blocked\",\"component\":\"cache\",\"metric\":\"clients.blocked\",\"fail\":{\"gt\":100}}]}}")
                .getBytes(StandardCharsets.UTF_8));
        File out = dir.resolve("telegraf.json").toFile();
        Streams s = new Streams();
        assertEquals(0, WirCollect.run(new String[] {"--jtl", PLAIN_JTL.getPath(), "--annotations", annotations.toString(),
                "--out", out.getPath(), "--csv", file.toString(), "--from", "telegraf", "--step", "15s", "--no-wait"},
                s.outStream(), s.errStream(), Collections.<String, String>emptyMap()), s.out() + s.err());
        String console = s.out() + s.err();
        assertTrue(console.contains("cache/clients.blocked has ") && console.contains("with no value (an empty cell or NaN)"
                + " - gaps in the export, not a coarser interval"), console);
        assertFalse(console.contains("pass --step 30s"), console);
    }

    @Test
    void aTemplateQuerysBlankRowsAreCountedUnderTheTextTheFileWritesAndNotAdvisedAsACoarserStep() throws Exception {
        // N5 reads an interpolating query's rows under the text the file writes, ${env.ns} and all; the
        // blank-row count asked the resolved text, found no rows, and a half-blank 5 s export was told
        // "pass --step 10s" - the advice that reads half-missing data as covered (the 4.1.33 review, finding 3).
        ReportData run = new JtlParser().parse(PLAIN_JTL, WirCollect.DEFAULT_TEST_NAME);
        long start = run.getMetadata().getStartTime().toEpochMilli();
        long end = run.getMetadata().getEndTime().toEpochMilli();
        StringBuilder csv = new StringBuilder("time,component,metric,instance,value\n");
        int i = 0;
        for (long t = start - 5_000; t <= end + 5_000; t += 5_000, i++) {
            csv.append(t).append(",app,\"up{ns=\"\"${env.ns}\"\"}\",,").append(i % 2 == 0 ? "1" : "").append('\n');
        }
        Path file = dir.resolve("template.csv");
        Files.write(file, csv.toString().getBytes(StandardCharsets.UTF_8));
        Path annotations = dir.resolve("template.json");
        Files.write(annotations, ("{\"serverMetrics\":{\"components\":{\"app\":{\"type\":\"custom\"}},"
                + "\"environments\":{\"e\":{\"vars\":{\"ns\":\"shop\"}}},\"defaultEnv\":\"e\",\"asserts\":["
                + "{\"id\":\"up\",\"component\":\"app\",\"query\":\"up{ns=\\\"${env.ns}\\\"}\",\"reduce\":{\"kind\":\"min\"},"
                + "\"fail\":{\"lt\":1}}]}}").getBytes(StandardCharsets.UTF_8));
        File out = dir.resolve("template-out.json").toFile();
        Streams s = new Streams();
        assertEquals(0, WirCollect.run(new String[] {"--jtl", PLAIN_JTL.getPath(), "--annotations", annotations.toString(),
                "--out", out.getPath(), "--csv", file.toString(), "--step", "5s", "--no-wait"},
                s.outStream(), s.errStream(), Collections.<String, String>emptyMap()), s.out() + s.err());
        String console = s.out() + s.err();
        assertTrue(console.contains("app/up{ns=\"shop\"} has ") && console.contains("with no value (an empty cell or NaN)"
                + " - gaps in the export, not a coarser interval"), console);
        assertFalse(console.contains("pass --step 10s"), console);
    }

    @Test
    void aLeftoverSeriesOfAnotherPeriodMovesNoShiftHint() throws Exception {
        // The shift is measured over one export, the series outside the run whose spans join: a leftover 20 h
        // after the run or 20 h before it made the hint for a series written 3 h late "690m" or took it away
        // (the 4.1.33 review, finding 4). Asserted by a custom query, and on a catalogue component whose
        // leftover is one of its own catalogue metrics, which the collection reads too (D1).
        ReportData run = new JtlParser().parse(PLAIN_JTL, WirCollect.DEFAULT_TEST_NAME);
        long start = run.getMetadata().getStartTime().toEpochMilli() / 1000 * 1000;
        long end = run.getMetadata().getEndTime().toEpochMilli();
        String[][] cases = {
            {"{\"serverMetrics\":{\"components\":{\"app\":{\"type\":\"custom\"}},\"asserts\":["
                + "{\"id\":\"aligned\",\"component\":\"app\",\"query\":\"aligned\",\"reduce\":{\"kind\":\"max\"},\"fail\":{\"gt\":100}},"
                + "{\"id\":\"shifted\",\"component\":\"app\",\"query\":\"shifted\",\"reduce\":{\"kind\":\"max\"},\"fail\":{\"gt\":100}}]}}",
                "app,aligned", "app,shifted", "app,leftover", "app/shifted"},
            {"{\"serverMetrics\":{\"components\":{\"db\":{\"type\":\"postgres\"}},\"asserts\":["
                + "{\"id\":\"up\",\"component\":\"db\",\"metric\":\"up\",\"fail\":{\"lt\":1}},"
                + "{\"id\":\"conns\",\"component\":\"db\",\"metric\":\"connections.used.pct\",\"fail\":{\"gt\":90}}]}}",
                "db,up", "db,connections.used.pct", "db,deadlocks", "db/connections.used.pct"},
        };
        for (String[] c : cases) {
            Path annotations = dir.resolve("shift.json");
            Files.write(annotations, c[0].getBytes(StandardCharsets.UTF_8));
            for (long leftover : new long[] {20 * 3_600_000L, -20 * 3_600_000L}) {
                StringBuilder csv = new StringBuilder("time,component,metric,instance,value\n");
                for (long t = start; t <= end + 1_000; t += 1_000) {
                    csv.append(t).append(',').append(c[1]).append(",,1\n");
                    csv.append(t + 3 * 3_600_000L).append(',').append(c[2]).append(",,55\n");
                }
                for (long t = start; t <= start + 60_000; t += 1_000) {
                    csv.append(t + leftover).append(',').append(c[3]).append(",,1\n");
                }
                Path file = dir.resolve("shift.csv");
                Files.write(file, csv.toString().getBytes(StandardCharsets.UTF_8));
                Streams s = new Streams();
                assertEquals(0, WirCollect.run(new String[] {"--jtl", PLAIN_JTL.getPath(), "--annotations", annotations.toString(),
                        "--out", dir.resolve("shift-out.json").toString(), "--csv", file.toString(), "--step", "1s", "--no-wait"},
                        s.outStream(), s.errStream(), Collections.<String, String>emptyMap()), s.out() + s.err());
                String console = s.out() + s.err();
                String line = java.util.Arrays.stream(console.split("\r?\n"))
                        .filter(l -> l.startsWith("wir-collect: FAILED " + c[4] + " - ")).findFirst().orElse(console);
                assertTrue(line.endsWith("They start 3h late, which is usually a time zone: were local times written with Z?"
                        + " Give the file's zone with --time-zone, or move the rows with --clock-offset -3h"), line);
            }
        }
    }

    // ---- --layout wide, --columns, --time-zone: Grafana's export --------------------------------

    @Test
    void layoutColumnsAndTimeZoneAreCsvFlagsAndAreRefusedWhenTheyCannotBeRead() throws Exception {
        String[] base = {"--jtl", "a", "--annotations", "b", "--out", "c"};
        java.util.function.Function<String[], String> refusal = more -> assertThrows(IllegalArgumentException.class,
                () -> WirCollect.parseArgs(concat(base, more))).getMessage();
        // Each is about how a CSV is read, so each goes with --csv.
        assertEquals("--layout goes with --csv", refusal.apply(new String[] {"--recording", "r", "--layout", "wide"}));
        assertEquals("--time-zone goes with --csv",
                refusal.apply(new String[] {"--prometheus-url", "https://p/api/v1", "--time-zone", "UTC"}));
        // Two layouts, named when another is given.
        assertEquals("--layout 'diagonal' is not a layout - one of long, wide",
                refusal.apply(new String[] {"--csv", "m.csv", "--layout", "diagonal"}));
        assertEquals("--layout needs a layout - one of long, wide", refusal.apply(new String[] {"--csv", "m.csv", "--layout="}));
        // A map of column headers exists only for a file whose columns are series.
        // On a long file, the slip is the long reader's own flag: the sentence names it.
        assertEquals("--columns goes with --layout wide - a long file's column names are --csv-columns",
                refusal.apply(new String[] {"--csv", "m.csv", "--columns", "map.csv"}));
        assertEquals("--columns goes with --layout wide - a long file's column names are --csv-columns",
                refusal.apply(new String[] {"--csv", "m.csv", "--layout", "long", "--columns", "map.csv"}));
        assertEquals("--columns goes with --layout wide", refusal.apply(new String[] {"--recording", "r", "--columns", "map.csv"}));
        assertEquals("--columns needs a file, e.g. columns.csv",
                refusal.apply(new String[] {"--csv", "m.csv", "--layout", "wide", "--columns="}));
        // A zone java.time cannot read is refused, never guessed at.
        assertEquals("--time-zone 'Mars/Olympus' is not a zone java.time can read - an IANA id such as Europe/Berlin,"
                + " UTC, or an offset such as +03:00", refusal.apply(new String[] {"--csv", "m.csv", "--time-zone", "Mars/Olympus"}));
        assertEquals("--time-zone needs a zone - an IANA id such as Europe/Berlin, UTC, or an offset such as +03:00",
                refusal.apply(new String[] {"--csv", "m.csv", "--time-zone="}));
        // A usage error, exit 1, through run() as well.
        Streams s = new Streams();
        assertEquals(1, WirCollect.run(concat(base, new String[] {"--csv", "m.csv", "--layout", "diagonal"}),
                s.outStream(), s.errStream(), Collections.<String, String>emptyMap()));
        assertTrue(s.err().contains("wir-collect: --layout 'diagonal' is not a layout"), s.err());

        // Good ones reach the source.
        com.jmeterwebinsightreport.core.servermetrics.ServerSource wide = WirCollect.collectionSource(WirCollect.parseArgs(
                concat(base, new String[] {"--csv", "m.csv", "--layout", " Wide ", "--columns", "map.csv",
                        "--time-zone", "Europe/Berlin"})));
        assertEquals(com.jmeterwebinsightreport.core.servermetrics.ServerSource.CsvLayout.WIDE, wide.csvLayout());
        assertEquals("map.csv", wide.csvColumns());
        assertEquals(java.time.ZoneId.of("Europe/Berlin"), wide.timeZone());
        for (String zone : new String[] {"UTC", "+03:00", "Z"}) {
            assertEquals(java.time.ZoneId.of(zone), WirCollect.collectionSource(WirCollect.parseArgs(
                    concat(base, new String[] {"--csv", "m.csv", "--time-zone", zone}))).timeZone(), zone);
        }
        com.jmeterwebinsightreport.core.servermetrics.ServerSource plain = WirCollect.collectionSource(
                WirCollect.parseArgs(concat(base, new String[] {"--csv", "m.csv"})));
        assertEquals(com.jmeterwebinsightreport.core.servermetrics.ServerSource.CsvLayout.LONG, plain.csvLayout());
        assertNull(plain.csvColumns());
        assertNull(plain.timeZone());

        // --help says what each does.
        s = new Streams();
        WirCollect.run(new String[] {"--help"}, s.outStream(), s.errStream(), Collections.<String, String>emptyMap());
        assertTrue(s.out().contains("  --layout long|wide "), s.out());
        assertTrue(s.out().contains("Series joined by time"), s.out());
        assertTrue(s.out().contains("  --columns MAP "), s.out());
        assertTrue(s.out().contains("  --time-zone ZONE "), s.out());
        // (--csv-columns and --component stand between the two since batch 4b; their own test pins the whole.)
        assertTrue(WirCollect.USAGE.contains("--csv FILE [--from TOOL] [--layout wide [--columns MAP]] "), WirCollect.USAGE);
        assertTrue(WirCollect.USAGE.contains(" [--time-zone ZONE])"), WirCollect.USAGE);
    }

    /** A wide export over plain.jtl's window (22:13:20 to 22:14:08 UTC), a row every {@code everySeconds}. */
    private Path grafanaExport(String name, int everySeconds) throws Exception {
        StringBuilder sb = new StringBuilder("\"Time\",\"orders-db/connections.used.pct/pg-1\","
                + "\"orders-db:5432 pg_stat_activity_count\",\"Free text\"\r\n");
        for (int t = 0; t <= 48; t += everySeconds) {
            sb.append(1_700_000_000_000L + t * 1000L).append(',').append(40 + t % 7).append(",41,9\r\n");
        }
        Path p = dir.resolve(name);
        Files.write(p, sb.toString().getBytes(StandardCharsets.UTF_8));
        return p;
    }

    @Test
    void aWideExportIsCollectedAndItsUnmappedColumnsAndASpacingCoarserThanTheStepAreSaid() throws Exception {
        Path componentsOnly = dir.resolve("components-only.json");
        Files.write(componentsOnly, ("{\"serverMetrics\":{\"components\":{"
                + "\"orders-db\":{\"type\":\"postgres\"}},\"asserts\":[]}}").getBytes(StandardCharsets.UTF_8));
        Path csv = grafanaExport("grafana.csv", 12);
        File out = dir.resolve("wide.json").toFile();
        Streams s = new Streams();
        assertEquals(0, WirCollect.run(new String[] {"--jtl", PLAIN_JTL.getPath(), "--annotations", componentsOnly.toString(),
                "--out", out.getPath(), "--csv", csv.toString(), "--layout", "wide", "--time-zone", "UTC",
                "--step", "5s", "--no-wait"}, s.outStream(), s.errStream(), Collections.<String, String>emptyMap()),
                s.out() + s.err());
        // A column neither the convention nor a map names is ignored, and said - never guessed at.
        assertTrue(s.out().contains("wir-collect: 2 columns not mapped to a component and metric:"
                + " \"orders-db:5432 pg_stat_activity_count\", \"Free text\""), s.out());
        // The export's interval against the coverage grid: 12 s rows counted in 5 s slots.
        assertTrue(s.out().contains("wir-collect: orders-db/connections.used.pct points are 12s apart but --step is 5s"
                + " - coverage counts 5s slots; pass --step 12s"), s.out());

        ServerMetricsPayload p = new ServerMetricsPayloadLoader()
                .read(out, RunIdentity.of(new JtlParser().parse(PLAIN_JTL, WirCollect.DEFAULT_TEST_NAME))).payload();
        assertNotNull(p);
        assertEquals("wide", p.getSources().get(0).getLayout());
        assertEquals("UTC", p.getSources().get(0).getTimeZone());
        ServerMetricsPayload.SeriesRecord conns = p.getSeries().get(0);
        assertEquals("connections.used.pct", conns.getMetric());
        assertEquals(5, conns.getInstances().get(0).getPoints().size(), conns.getInstances().toString());
        assertEquals(40.0, conns.getInstances().get(0).getPoints().get(0).getValue());

        // At the export's own spacing there is nothing to say. A --columns map names "Free text";
        // its entry for a column the export does not have maps nothing, and is said.
        Path map = dir.resolve("columns.csv");
        Files.write(map, ("column,component,metric,instance\nFree text,orders-db,deadlocks,pg-1\n"
                + "Replication lag,orders-db,replication.lag.seconds,pg-1\n").getBytes(StandardCharsets.UTF_8));
        Streams matched = new Streams();
        File mapped = dir.resolve("matched.json").toFile();
        assertEquals(0, WirCollect.run(new String[] {"--jtl", PLAIN_JTL.getPath(), "--annotations", componentsOnly.toString(),
                "--out", mapped.getPath(), "--csv", csv.toString(), "--layout", "wide", "--columns", map.toString(),
                "--step", "12s", "--no-wait"}, matched.outStream(), matched.errStream(), Collections.<String, String>emptyMap()),
                matched.out() + matched.err());
        assertFalse(matched.out().contains("points are"), matched.out());
        assertTrue(matched.out().contains("wir-collect: 1 column not mapped to a component and metric:"
                + " \"orders-db:5432 pg_stat_activity_count\""), matched.out());
        assertTrue(matched.out().contains("wir-collect: columns.csv names 1 column that grafana.csv does not have,"
                + " so it maps nothing: \"Replication lag\""), matched.out());
        ServerMetricsPayload m = new ServerMetricsPayloadLoader()
                .read(mapped, RunIdentity.of(new JtlParser().parse(PLAIN_JTL, WirCollect.DEFAULT_TEST_NAME))).payload();
        assertNotNull(m);
        assertNull(m.getSources().get(0).getTimeZone(), "no --time-zone, none recorded");
        boolean deadlocks = false;
        for (ServerMetricsPayload.SeriesRecord series : m.getSeries()) {
            deadlocks |= "deadlocks".equals(series.getMetric());
        }
        assertTrue(deadlocks, "the mapped column was collected: " + m.getSeries());

        // ...and a long file says nothing of columns - having read it, so the silence means something.
        Streams longFile = new Streams();
        assertEquals(0, WirCollect.run(new String[] {"--jtl", PLAIN_JTL.getPath(), "--annotations", componentsOnly.toString(),
                "--out", dir.resolve("long.json").toString(), "--csv", "../test-plans/server-catalogue/e27-metrics.csv",
                "--step", "1s", "--no-wait"}, longFile.outStream(), longFile.errStream(), Collections.<String, String>emptyMap()),
                longFile.out() + longFile.err());
        assertTrue(longFile.out().contains("wir-collect: OK orders-db/connections.used.pct coverage="), longFile.out());
        assertFalse(longFile.out().contains("not mapped") || longFile.out().contains("do not ask for")
                || longFile.out().contains("points are"), longFile.out());
    }

    /**
     * The committed payloads are the collector's output, frozen on the day they were collected, and
     * every browser fixture and golden reads them. Without this, a change to what the collector
     * writes - a reason's words, a status, a point - could never fail anything: the fixtures kept
     * showing the old collector's work (research UI-10). Re-collected here with today's code and
     * compared series by series; only the collection's identity (collectionId, collectedAt) and the
     * CSV's recorded path may differ. When it fails, re-collect the file with the command in its
     * README and commit it with the change that moved it.
     */
    @Test
    void theCommittedPayloadsAreWhatTodaysCollectorWritesFromTheirCsv() throws Exception {
        String[][] cases = {
                {"../test-plans/server-metrics/e26-server.json", "../test-plans/server-metrics/e26-metrics.csv",
                        "../test-plans/server-metrics/server-metrics.json"},
                {"../test-plans/server-catalogue/e27-server.json", "../test-plans/server-catalogue/e27-metrics.csv",
                        "../test-plans/server-catalogue/server-metrics.json"},
                {"../test-plans/goldens/gate-server.json", "../test-plans/goldens/server-metrics.csv",
                        "../test-plans/goldens/server-metrics.json"},
        };
        com.fasterxml.jackson.databind.ObjectMapper json = new com.fasterxml.jackson.databind.ObjectMapper();
        for (String[] c : cases) {
            Path out = dir.resolve(new File(c[2]).getParentFile().getName() + ".json");
            Streams s = new Streams();
            assertEquals(0, WirCollect.run(new String[] {"--jtl", PLAIN_JTL.getPath(), "--annotations", c[0],
                    "--csv", c[1], "--step", "1s", "--out", out.toString(), "--no-wait"},
                    s.outStream(), s.errStream(), Collections.<String, String>emptyMap()), s.out() + s.err());
            com.fasterxml.jackson.databind.JsonNode now = json.readTree(out.toFile());
            com.fasterxml.jackson.databind.JsonNode committed = json.readTree(new File(c[2]));
            assertEquals(committed.get("runId"), now.get("runId"), c[2]);
            assertEquals(committed.get("window"), now.get("window"), c[2]);
            assertEquals(committed.get("series"), now.get("series"), c[2] + " is not what today's collector writes from "
                    + c[1] + " - re-collect it with the command in its README and commit it with the change");
            for (int i = 0; i < committed.get("sources").size(); i++) {
                com.fasterxml.jackson.databind.node.ObjectNode a =
                        ((com.fasterxml.jackson.databind.node.ObjectNode) committed.get("sources").get(i)).deepCopy();
                com.fasterxml.jackson.databind.node.ObjectNode b =
                        ((com.fasterxml.jackson.databind.node.ObjectNode) now.get("sources").get(i)).deepCopy();
                a.remove("resolvedUrl");
                b.remove("resolvedUrl");
                assertEquals(a, b, c[2] + " sources[" + i + "]");
            }
        }
    }

    @Test
    void withoutStepOrLayoutACsvsOwnIntervalAndGrafanasWideHeaderAreUsedAndSaid() throws Exception {
        // Decision 12. The goldens' CSV is one row a second: with no --step it is collected at 1s,
        // as with --step 1s (the same series), and the line names the flag that overrides it.
        Path measured = dir.resolve("measured.json");
        Streams s = new Streams();
        assertEquals(0, WirCollect.run(new String[] {"--jtl", PLAIN_JTL.getPath(), "--annotations",
                "../test-plans/goldens/gate-server.json", "--csv", "../test-plans/goldens/server-metrics.csv",
                "--out", measured.toString(), "--no-wait"},
                s.outStream(), s.errStream(), Collections.<String, String>emptyMap()), s.out() + s.err());
        assertTrue(s.out().contains("wir-collect: step 1s, measured from the file's rows - pass --step to collect at another"),
                s.out());
        com.fasterxml.jackson.databind.JsonNode got = new com.fasterxml.jackson.databind.ObjectMapper().readTree(measured.toFile());
        com.fasterxml.jackson.databind.JsonNode committed = new com.fasterxml.jackson.databind.ObjectMapper()
                .readTree(new File("../test-plans/goldens/server-metrics.json"));
        // The same points as the committed --step 1s collection. Its counts differ only where a given step and a
        // measured one may (spec 007): the sparse series has two points inside the run, which give no spacing of
        // their own, so a measured collection claims no coverage for it, where --step 1s counts 2 of 48.
        assertEquals(committed.get("series").size(), got.get("series").size());
        for (int i = 0; i < got.get("series").size(); i++) {
            com.fasterxml.jackson.databind.JsonNode a = committed.get("series").get(i);
            com.fasterxml.jackson.databind.JsonNode b = got.get("series").get(i);
            assertEquals(a.get("instances"), b.get("instances"), a.get("query").asText());
            if ("sparse".equals(a.get("query").asText())) {
                assertEquals("OK", b.get("status").asText());
                assertNull(b.get("coverage"), "two points say nothing of a spacing: " + b);
            } else {
                assertEquals(a.get("coverage"), b.get("coverage"), a.get("query").asText());
                assertEquals(a.get("status"), b.get("status"), a.get("query").asText());
            }
        }
        assertEquals(1000, got.get("sources").get(0).get("stepMillis").asLong());
        // Spec 007: the payload says where its step came from, so the report counts each series on it.
        assertEquals("measured", got.get("sources").get(0).get("stepFrom").asText());

        // An explicit --step wins, and nothing is said.
        Streams given = new Streams();
        assertEquals(0, WirCollect.run(new String[] {"--jtl", PLAIN_JTL.getPath(), "--annotations",
                "../test-plans/goldens/gate-server.json", "--csv", "../test-plans/goldens/server-metrics.csv",
                "--step", "15s", "--out", dir.resolve("given.json").toString(), "--no-wait"},
                given.outStream(), given.errStream(), Collections.<String, String>emptyMap()), given.out() + given.err());
        assertFalse(given.out().contains("measured from the file"), given.out());
        assertEquals("given", new com.fasterxml.jackson.databind.ObjectMapper().readTree(dir.resolve("given.json").toFile())
                .get("sources").get(0).get("stepFrom").asText());

        // A Grafana wide download, no --layout: read as wide, and said.
        Path wide = dir.resolve("wide.csv");
        StringBuilder rows = new StringBuilder("Time,kafka/up\n");
        for (long t = 1700000000000L; t <= 1700000049000L; t += 1000) {
            rows.append(t).append(",1\n");
        }
        Files.write(wide, rows.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        Streams w = new Streams();
        assertEquals(0, WirCollect.run(new String[] {"--jtl", PLAIN_JTL.getPath(), "--annotations",
                "../test-plans/goldens/gate-server.json", "--csv", wide.toString(),
                "--out", dir.resolve("wide.json").toString(), "--no-wait"},
                w.outStream(), w.errStream(), Collections.<String, String>emptyMap()), w.out() + w.err());
        assertTrue(w.out().contains("wir-collect: layout wide, read from the header"), w.out());
        assertTrue(w.out().contains("wir-collect: OK kafka/up"), w.out());
    }

    @Test
    void aComponentWhoseEveryCatalogueMetricCameBackEmptyIsSaidOnceAboutTheComponent() throws Exception {
        // Only events' rows: orders-db's one asserted metric comes back EMPTY, and the cause is the
        // component (its match, or an exporter nobody scrapes), so the collector says so about it.
        Path csv = dir.resolve("only-events.csv");
        StringBuilder rows = new StringBuilder("time,component,metric,instance,value\n");
        for (String line : Files.readAllLines(new File("../test-plans/server-catalogue/e27-metrics.csv").toPath())) {
            if (line.contains(",events,")) {
                rows.append(line).append('\n');
            }
        }
        Files.write(csv, rows.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        Streams s = new Streams();
        assertEquals(0, WirCollect.run(new String[] {"--jtl", PLAIN_JTL.getPath(), "--annotations",
                "../test-plans/server-catalogue/e27-server.json", "--csv", csv.toString(), "--step", "1s",
                "--out", dir.resolve("p.json").toString(), "--no-wait"},
                s.outStream(), s.errStream(), Collections.<String, String>emptyMap()), s.out() + s.err());
        assertTrue(s.out().contains("wir-collect: WARNING component orders-db: every catalogue metric it asks for (1)"
                + " came back empty - this source has none of its postgres series, or its exporter is not collected"),
                s.out());
        assertFalse(s.out().contains("component events:"), s.out());
    }

    @Test
    void aLongFileNamesItsUnaskedSeriesTheRunWindowAndRefusesAMissingFile() throws Exception {
        Path ann = dir.resolve("custom.json");
        Files.write(ann, ("{\"serverMetrics\":{\"components\":{\"app\":{\"type\":\"custom\"}},"
                + "\"asserts\":[{\"id\":\"cpu\",\"component\":\"app\",\"query\":\"cpu.pct\",\"fail\":{\"gt\":90}}]}}")
                .getBytes(StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder("time,component,metric,instance,value\n");
        for (int t = 0; t <= 48; t++) {
            sb.append(1_700_000_000_000L + t * 1000L).append(",App,cpu.pct,,41\n");
        }
        Path csv = dir.resolve("case.csv");
        Files.write(csv, sb.toString().getBytes(StandardCharsets.UTF_8));
        Streams s = new Streams();
        assertEquals(0, WirCollect.run(new String[] {"--jtl", PLAIN_JTL.getPath(), "--annotations", ann.toString(),
                "--out", dir.resolve("case.json").toString(), "--csv", csv.toString(), "--step", "1s", "--no-wait"},
                s.outStream(), s.errStream(), Collections.<String, String>emptyMap()), s.out() + s.err());
        // The near-miss fails the asked series by name, and the rows' own name is listed.
        assertTrue(s.out().contains("wir-collect: FAILED app/cpu.pct - no row names component app, metric cpu.pct;"
                + " 49 rows name App/cpu.pct"), s.out());
        assertTrue(s.out().contains("wir-collect: 1 series in the file is not asked for by the annotations"
                + " (component/metric must match exactly): \"App/cpu.pct\""), s.out());
        assertTrue(s.out().contains("wir-collect: run window 2023-11-14T22:13:20.026Z .. 2023-11-14T22:14:08.490Z ("),
                s.out());

        // A --csv that does not exist is a usage fault, as a missing --jtl is: nothing written, exit 1.
        Streams missing = new Streams();
        assertEquals(1, WirCollect.run(new String[] {"--jtl", PLAIN_JTL.getPath(), "--annotations", ann.toString(),
                "--out", dir.resolve("missing.json").toString(), "--csv", dir.resolve("nope.csv").toString(),
                "--no-wait"}, missing.outStream(), missing.errStream(), Collections.<String, String>emptyMap()));
        assertTrue(missing.err().contains("wir-collect: CSV file does not exist: "), missing.err());
        assertFalse(Files.exists(dir.resolve("missing.json")));
    }

    @Test
    void aWideColumnNamingASeriesTheAnnotationsDoNotAskForIsSaid() throws Exception {
        // A legend with a typo in the component is component/metric/instance to the convention, so it
        // is not "not mapped" - and nothing asks for order-db. Without this line the only trace is an
        // EMPTY orders-db series, with nothing pointing at the column that held its data.
        Path componentsOnly = dir.resolve("components-only.json");
        Files.write(componentsOnly, ("{\"serverMetrics\":{\"components\":{"
                + "\"orders-db\":{\"type\":\"postgres\"}},\"asserts\":[]}}").getBytes(StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder("\"Time\",\"order-db/connections.used.pct/pg-1\","
                + "\"orders-db/connections.active/pg-1\"\r\n");
        for (int t = 0; t <= 48; t++) {
            sb.append(1_700_000_000_000L + t * 1000L).append(",41,7\r\n");
        }
        Path csv = dir.resolve("typo.csv");
        Files.write(csv, sb.toString().getBytes(StandardCharsets.UTF_8));
        Streams s = new Streams();
        assertEquals(0, WirCollect.run(new String[] {"--jtl", PLAIN_JTL.getPath(), "--annotations", componentsOnly.toString(),
                "--out", dir.resolve("typo.json").toString(), "--csv", csv.toString(), "--layout", "wide",
                "--step", "1s", "--no-wait"}, s.outStream(), s.errStream(), Collections.<String, String>emptyMap()),
                s.out() + s.err());
        assertTrue(s.out().contains("wir-collect: 1 column names a component and metric the annotations do not ask for:"
                + " \"order-db/connections.used.pct/pg-1\""), s.out());
        assertFalse(s.out().contains("not mapped"), s.out());
        assertTrue(s.out().contains("wir-collect: OK orders-db/connections.active coverage=100%"), s.out());
    }

    @Test
    void theNotAskedForLineCountsAndCutsShortAsTheUnmappedOneDoes() {
        assertEquals("2 columns name a component and metric the annotations do not ask for: \"a/b\", \"c/d/e\"",
                WirCollect.unaskedColumnsLine(java.util.Arrays.asList("a/b", "c/d/e")));
        assertNull(WirCollect.unaskedColumnsLine(Collections.<String>emptyList()));
    }

    @Test
    void theSpacingWarningIsForASpacingMoreThanHalfAStepAboveTheStepOrOneThatLeftTheSeriesShortOfTheFloor() {
        ServerMetricsPayload.SeriesRecord s = new ServerMetricsPayload.SeriesRecord();
        s.setComponent("orders-db");
        s.setMetric("up");
        s.setStatus("OK");
        java.util.function.IntFunction<ServerMetricsPayload.SeriesRecord> every = ms -> {
            ServerMetricsPayload.InstanceRecord inst = new ServerMetricsPayload.InstanceRecord();
            List<ServerMetricsPayload.Point> pts = new java.util.ArrayList<>();
            for (int i = 0; i < 5; i++) {
                pts.add(new ServerMetricsPayload.Point(1_700_000_000_000L + (long) i * ms, 1));
            }
            inst.setPoints(pts);
            s.setInstances(Collections.singletonList(inst));
            return s;
        };
        assertEquals("orders-db/up points are 60s apart but --step is 15s - coverage counts 15s slots; pass --step 60s",
                WirCollect.spacingWarning("orders-db/up", every.apply(60_000), 15_000));
        // 1.5 x the step is still the step's grid, near enough: nothing to say.
        assertNull(WirCollect.spacingWarning("orders-db/up", every.apply(22_500), 15_000));
        assertNotNull(WirCollect.spacingWarning("orders-db/up", every.apply(22_501), 15_000));
        assertNull(WirCollect.spacingWarning("orders-db/up", every.apply(15_000), 15_000));
        // Finer than the step is never a coverage problem.
        assertNull(WirCollect.spacingWarning("orders-db/up", every.apply(1_000), 15_000));
        assertEquals("orders-db/up points are 7.5s apart but --step is 1s - coverage counts 1s slots; pass --step 7.5s",
                WirCollect.spacingWarning("orders-db/up", every.apply(7_500), 1_000));

        // F-700: events a minute, from a rate or a sum, go by the step too: too short a one reads a rate too low. Rows as
        // far apart as the events are no coarser export, though, and the wider step would spread each event over it. A raw
        // total has a row for every period.
        String count = "orders-db/up points are 180s apart but --step is 10s - coverage counts 10s slots, and the count per"
                + " minute may go by them; pass --step 180s, or keep 10s if the file leaves out the periods with no event";
        s.setReadAs(new ServerMetricsPayload.ReadAs("datadog", "postgresql.deadlocks", "rate", 60));
        assertEquals(count, WirCollect.spacingWarning("orders-db/up", every.apply(180_000), 10_000));
        s.setReadAs(new ServerMetricsPayload.ReadAs("datadog", "oom_kill.oom_process.count", "sum-per-period", 60));
        assertEquals(count, WirCollect.spacingWarning("orders-db/up", every.apply(180_000), 10_000));
        s.setReadAs(new ServerMetricsPayload.ReadAs("telegraf", "postgresql.deadlocks", "counter", 60));
        assertEquals("orders-db/up points are 180s apart but --step is 10s - coverage counts 10s slots; pass --step 180s",
                WirCollect.spacingWarning("orders-db/up", every.apply(180_000), 10_000));
        s.setReadAs(null);

        // Above the step and within 1.5 x it, said when it cost the series coverage: 20 s rows, a common
        // panel interval, in 15 s slots cover three slots in four - 75%, PARTIAL (spec 007: the collector
        // writes no INSUFFICIENT; a series it found short is PARTIAL), for a reason no other line gives.
        assertNull(WirCollect.spacingWarning("orders-db/up", every.apply(20_000), 15_000), "nothing was missed");
        s.setStatus("PARTIAL");
        assertEquals("orders-db/up points are 20s apart but --step is 15s - coverage counts 15s slots; pass --step 20s",
                WirCollect.spacingWarning("orders-db/up", every.apply(20_000), 15_000));
        // ...and never at or under the step: short there is missing data, not a coarse export.
        assertNull(WirCollect.spacingWarning("orders-db/up", every.apply(15_000), 15_000));
        assertNull(WirCollect.spacingWarning("orders-db/up", every.apply(1_000), 15_000));
        s.setInstances(Collections.<ServerMetricsPayload.InstanceRecord>emptyList());
        assertNull(WirCollect.spacingWarning("orders-db/up", s, 15_000), "no points, no spacing");
    }

    @Test
    void blankRowsAreSaidBesideTheSpacingWarningAndCalledTheGapsOnlyWhenTheyMadeThem() {
        // F16. Points 60 s apart under --step 15s.
        ServerMetricsPayload.SeriesRecord s = new ServerMetricsPayload.SeriesRecord();
        s.setComponent("orders-db");
        s.setMetric("up");
        s.setStatus("OK");
        ServerMetricsPayload.InstanceRecord inst = new ServerMetricsPayload.InstanceRecord();
        List<ServerMetricsPayload.Point> pts = new java.util.ArrayList<>();
        for (int i = 0; i < 5; i++) {
            pts.add(new ServerMetricsPayload.Point(1_700_000_000_000L + i * 60_000L, 1));
        }
        inst.setPoints(pts);
        s.setInstances(Collections.singletonList(inst));
        // The rows are 60 s apart too, three of them blank: the interval and the blanks, both - the
        // blanks are not called "not a coarser interval", which here it is.
        assertEquals(java.util.Arrays.asList(
                "orders-db/up points are 60s apart but --step is 15s - coverage counts 15s slots; pass --step 60s",
                "orders-db/up has 3 rows with no value (an empty cell or NaN) - gaps in the export"),
                WirCollect.spacingLines("orders-db/up", s, 3, 60_000, 15_000));
        // The rows are at the step and the blanks left the points 60 s apart: the blanks only, as gaps.
        assertEquals(Collections.singletonList("orders-db/up has 12 rows with no value (an empty cell or NaN) - gaps"
                + " in the export, not a coarser interval"), WirCollect.spacingLines("orders-db/up", s, 12, 15_000, 15_000));
        // No blank rows: the warning alone.
        assertEquals(Collections.singletonList(
                "orders-db/up points are 60s apart but --step is 15s - coverage counts 15s slots; pass --step 60s"),
                WirCollect.spacingLines("orders-db/up", s, 0, 0, 15_000));
        // No warning: nothing, blank rows or not.
        assertTrue(WirCollect.spacingLines("orders-db/up", s, 3, 60_000, 60_000).isEmpty());

        // 20 s rows, one blank, in 15 s slots: within 1.5 x, but they left the series PARTIAL, so
        // they are a coarser interval - said, and the blank is not called "not a coarser interval".
        ServerMetricsPayload.SeriesRecord twenty = new ServerMetricsPayload.SeriesRecord();
        twenty.setComponent("orders-db");
        twenty.setMetric("up");
        twenty.setStatus("PARTIAL");
        ServerMetricsPayload.InstanceRecord at20 = new ServerMetricsPayload.InstanceRecord();
        List<ServerMetricsPayload.Point> pts20 = new java.util.ArrayList<>();
        for (int i = 0; i < 9; i++) {
            if (i != 4) {
                pts20.add(new ServerMetricsPayload.Point(1_700_000_000_000L + i * 20_000L, 1));
            }
        }
        at20.setPoints(pts20);
        twenty.setInstances(Collections.singletonList(at20));
        assertEquals(java.util.Arrays.asList(
                "orders-db/up points are 20s apart but --step is 15s - coverage counts 15s slots; pass --step 20s",
                "orders-db/up has 1 row with no value (an empty cell or NaN) - gaps in the export"),
                WirCollect.spacingLines("orders-db/up", twenty, 1, 20_000, 15_000));

        // A raw 15 s export jittered by a few ms reads 15002ms apart: the step itself. An outage left it
        // PARTIAL, which is missing data - no "pass --step 15.002s", and its blanks are gaps.
        ServerMetricsPayload.SeriesRecord jittered = new ServerMetricsPayload.SeriesRecord();
        jittered.setComponent("orders-db");
        jittered.setMetric("up");
        jittered.setStatus("PARTIAL");
        ServerMetricsPayload.InstanceRecord atJitter = new ServerMetricsPayload.InstanceRecord();
        List<ServerMetricsPayload.Point> ptsJitter = new java.util.ArrayList<>();
        for (int i = 0; i < 9; i++) {
            ptsJitter.add(new ServerMetricsPayload.Point(1_700_000_000_000L + i * 15_002L, 1));
        }
        atJitter.setPoints(ptsJitter);
        jittered.setInstances(Collections.singletonList(atJitter));
        assertNull(WirCollect.spacingWarning("orders-db/up", jittered, 15_000));
        assertTrue(WirCollect.spacingLines("orders-db/up", jittered, 0, 0, 15_000).isEmpty());
    }

    // ---- the measured step (decision 12) -----------------------------------------------------------

    private Map<String, String> csvOpts(String name, String text) throws Exception {
        Path csv = dir.resolve(name);
        Files.write(csv, text.getBytes(StandardCharsets.UTF_8));
        Map<String, String> opts = new java.util.LinkedHashMap<>();
        opts.put("csv", csv.toString());
        return opts;
    }

    @Test
    void aMeasuredStepIsTakenHoweverFewPointsItLeavesInTheRun() throws Exception {
        // Spec 007 (FR-003): the 10-points rule (F5) is gone. A 10-minute rollup over a 35-minute run is taken, and
        // the report judges its four points and says on how many.
        StringBuilder rows = new StringBuilder("time,component,metric,value\n");
        for (int i = 0; i < 6; i++) {
            rows.append(1_700_000_000_000L + i * 600_000L).append(",app,cpu,1\n");
        }
        Map<String, String> opts = csvOpts("rollup.csv", rows.toString());
        ServerMetricsPayload.Window run = new ServerMetricsPayload.Window(1_700_000_000_000L, 1_700_002_100_000L, null);
        assertEquals(Collections.singletonList("step 10m, measured from the file's rows - pass --step to collect at another"),
                WirCollect.measureCsv(opts, new com.jmeterwebinsightreport.core.servermetrics.collect.CsvSource(), run,
                        null));
        assertEquals("10m", opts.get("step"));
        // The same rows over a 100-minute run: taken as well.
        Map<String, String> longer = csvOpts("rollup.csv", rows.toString());
        assertEquals(Collections.singletonList("step 10m, measured from the file's rows - pass --step to collect at another"),
                WirCollect.measureCsv(longer, new com.jmeterwebinsightreport.core.servermetrics.collect.CsvSource(),
                        new ServerMetricsPayload.Window(1_700_000_000_000L, 1_700_006_000_000L, null), null));
        assertEquals("10m", longer.get("step"));
    }

    @Test
    void nothingMeasuredSaysNothing() throws Exception {
        ServerMetricsPayload.Window run = new ServerMetricsPayload.Window(1_700_000_000_000L, 1_700_003_600_000L, null);
        // Scattered timestamps, 10, 12 and 11 s apart: no gap repeats (F6).
        Map<String, String> jitter = csvOpts("jitter.csv", "time,component,metric,value\n1700000000000,app,cpu,1\n"
                + "1700000010000,app,cpu,1\n1700000022000,app,cpu,1\n1700000033000,app,cpu,1\n");
        assertTrue(WirCollect.measureCsv(jitter, new com.jmeterwebinsightreport.core.servermetrics.collect.CsvSource(),
                run, null).isEmpty());
        assertFalse(jitter.containsKey("step"));
        // Epoch microseconds: the reader refuses them, and nothing is measured first (F11).
        StringBuilder micros = new StringBuilder("time,component,metric,value\n");
        for (int i = 0; i < 6; i++) {
            micros.append(1_700_000_000_000_000L + i * 15_000_000L).append(",app,cpu,1\n");
        }
        Map<String, String> us = csvOpts("micros.csv", micros.toString());
        assertTrue(WirCollect.measureCsv(us, new com.jmeterwebinsightreport.core.servermetrics.collect.CsvSource(),
                run, null).isEmpty());
        assertFalse(us.containsKey("step"));
    }

    @Test
    void theStepIsMeasuredUnderTheFlagsTheCollectionReadsTheFileWith() throws Exception {
        ServerMetricsPayload.Window run = new ServerMetricsPayload.Window(1_700_000_000_000L, 1_700_003_600_000L, null);
        // A descending export (F10), a capitalised --csv-columns key over a mapped value column (F8, F9).
        StringBuilder rows = new StringBuilder("TS,name,reading\n");
        for (int i = 9; i >= 0; i--) {
            rows.append(1_700_000_000_000L + i * 30_000L).append(",cpu,").append(i).append('\n');
        }
        Map<String, String> opts = csvOpts("mapped.csv", rows.toString());
        opts.put("csv-columns", "Time=ts,metric=name,value=reading");
        opts.put("component", "app");
        com.jmeterwebinsightreport.core.servermetrics.collect.CsvSource reader =
                new com.jmeterwebinsightreport.core.servermetrics.collect.CsvSource();
        assertEquals(Collections.singletonList("step 30s, measured from the file's rows - pass --step to collect at another"),
                WirCollect.measureCsv(opts, reader, run, null));
        assertEquals("30s", opts.get("step"));
        // A file mixing a 1 s series and a 15 s one is collected at 15 s (F7).
        StringBuilder mixed = new StringBuilder("time,component,metric,value\n");
        for (int i = 0; i < 300; i++) {
            mixed.append(1_700_000_000_000L + i * 1000L).append(",host,cpu,1\n");
        }
        for (int i = 0; i < 20; i++) {
            mixed.append(1_700_000_000_000L + i * 15_000L).append(",db,conns,1\n");
        }
        Map<String, String> both = csvOpts("mixed.csv", mixed.toString());
        WirCollect.measureCsv(both, new com.jmeterwebinsightreport.core.servermetrics.collect.CsvSource(), run, null);
        assertEquals("15s", both.get("step"));
        // A wide file read through --columns: each column a series, never rows paired by equal values (F8).
        StringBuilder wide = new StringBuilder("Time,orders-db CPU\n");
        for (int i = 0; i < 10; i++) {
            wide.append(1_700_000_000_000L + i * 15_000L).append(',').append(i % 2 == 0 ? 12 : 15).append('\n');
        }
        Map<String, String> legend = csvOpts("legend.csv", wide.toString());
        Path map = dir.resolve("legend-map.csv");
        Files.write(map, "column,component,metric,instance\norders-db CPU,orders-db,cpu,\n".getBytes(StandardCharsets.UTF_8));
        legend.put("layout", "wide");
        legend.put("columns", map.toString());
        assertEquals(Collections.singletonList("step 15s, measured from the file's rows - pass --step to collect at another"),
                WirCollect.measureCsv(legend, new com.jmeterwebinsightreport.core.servermetrics.collect.CsvSource(), run,
                        null));
    }

    @Test
    void theStepIsMeasuredOverTheSeriesTheAssertsReadAndACoarseSeriesNoAssertNamesSetsNothing() throws Exception {
        // 1 s rows of app/cpu, which an assert reads, beside 10 s rows of app/mem, which none does, over
        // plain.jtl's 48 s window. Measured over the whole file the step was 10 s, and cpu's gaps were
        // counted in 10 s slots.
        StringBuilder rows = new StringBuilder("time,component,metric,value\n");
        for (int t = -5; t <= 55; t++) {
            rows.append(1_700_000_000_000L + t * 1000L).append(",app,cpu,1\n");
        }
        for (int t = -20; t <= 70; t += 10) {
            rows.append(1_700_000_000_000L + t * 1000L).append(",app,mem,1\n");
        }
        Path csv = dir.resolve("mixed-asked.csv");
        Files.write(csv, rows.toString().getBytes(StandardCharsets.UTF_8));
        String assertOn = "{\"id\":\"%s\",\"component\":\"app\",\"query\":\"%s\",\"reduce\":{\"kind\":\"max\"},\"fail\":{\"gt\":100}}";
        Path cpuOnly = dir.resolve("cpu-only.json");
        Files.write(cpuOnly, ("{\"serverMetrics\":{\"components\":{\"app\":{\"type\":\"custom\"}},\"asserts\":["
                + String.format(assertOn, "cpu", "cpu") + "]}}").getBytes(StandardCharsets.UTF_8));
        File out = dir.resolve("asked.json").toFile();
        Streams s = new Streams();
        assertEquals(0, WirCollect.run(new String[] {"--jtl", PLAIN_JTL.getPath(), "--annotations", cpuOnly.toString(),
                "--out", out.getPath(), "--csv", csv.toString(), "--no-wait"}, s.outStream(), s.errStream(),
                Collections.<String, String>emptyMap()), s.out() + s.err());
        assertTrue(s.out().contains("wir-collect: step 1s, measured from the file's rows - pass --step to collect at another"),
                s.out());
        ServerMetricsPayload p = new ServerMetricsPayloadLoader()
                .read(out, RunIdentity.of(new JtlParser().parse(PLAIN_JTL, WirCollect.DEFAULT_TEST_NAME))).payload();
        assertEquals(1000L, p.getSources().get(0).getStepMillis());

        // Asserted on too, the 10 s series is read, and the step is measured over it as well.
        Path both = dir.resolve("both.json");
        Files.write(both, ("{\"serverMetrics\":{\"components\":{\"app\":{\"type\":\"custom\"}},\"asserts\":["
                + String.format(assertOn, "cpu", "cpu") + "," + String.format(assertOn, "mem", "mem") + "]}}")
                .getBytes(StandardCharsets.UTF_8));
        Streams b = new Streams();
        assertEquals(0, WirCollect.run(new String[] {"--jtl", PLAIN_JTL.getPath(), "--annotations", both.toString(),
                "--out", dir.resolve("both-out.json").toString(), "--csv", csv.toString(), "--no-wait"}, b.outStream(),
                b.errStream(), Collections.<String, String>emptyMap()), b.out() + b.err());
        assertTrue(b.out().contains("wir-collect: step 10s, measured from the file's rows"), b.out());
    }

    // ---- --csv-columns, --component: a long export another tool named -----------------------------

    @Test
    void csvColumnsAndComponentAreLongCsvFlagsAndAreRefusedWhenTheyCannotBeRead() throws Exception {
        String[] base = {"--jtl", "a", "--annotations", "b", "--out", "c"};
        java.util.function.Function<String[], String> refusal = more -> assertThrows(IllegalArgumentException.class,
                () -> WirCollect.parseArgs(concat(base, more))).getMessage();
        // Each is about how a CSV is read, so each goes with --csv...
        assertEquals("--csv-columns goes with --csv", refusal.apply(new String[] {"--recording", "r", "--csv-columns", "time=_time"}));
        assertEquals("--component goes with --csv",
                refusal.apply(new String[] {"--prometheus-url", "https://p/api/v1", "--component", "orders-db"}));
        // ...and with the long layout: a wide file's columns are series, named by their headers or --columns.
        assertEquals("--csv-columns goes with the long layout - a wide file's columns are mapped by --columns",
                refusal.apply(new String[] {"--csv", "m.csv", "--layout", "wide", "--csv-columns", "time=_time"}));
        assertEquals("--component goes with the long layout - a wide file names each column's component in its header"
                + " or --columns", refusal.apply(new String[] {"--csv", "m.csv", "--layout", "wide", "--component", "db"}));
        // The spec's own refusals, naming the key.
        assertEquals("--csv-columns key 'metrc' is not one of time, component, metric, instance, value",
                refusal.apply(new String[] {"--csv", "m.csv", "--csv-columns", "time=_time,metrc=_field"}));
        assertEquals("--csv-columns gives value twice",
                refusal.apply(new String[] {"--csv", "m.csv", "--csv-columns", "value=_value,value=v"}));
        assertEquals("--csv-columns time= names no column", refusal.apply(new String[] {"--csv", "m.csv", "--csv-columns", "time="}));
        assertEquals("--csv-columns needs key=column pairs, e.g. time=_time,value=_value",
                refusal.apply(new String[] {"--csv", "m.csv", "--csv-columns="}));
        assertEquals("--component needs a component id, e.g. orders-db",
                refusal.apply(new String[] {"--csv", "m.csv", "--component", " "}));
        // A row's component is said in one place.
        assertEquals("--component and --csv-columns component= both say which component a row is in - give one",
                refusal.apply(new String[] {"--csv", "m.csv", "--csv-columns", "component=svc", "--component", "orders-db"}));
        // A usage error, exit 1, through run() as well.
        Streams s = new Streams();
        assertEquals(1, WirCollect.run(concat(base, new String[] {"--csv", "m.csv", "--csv-columns", "metrc=_field"}),
                s.outStream(), s.errStream(), Collections.<String, String>emptyMap()));
        assertTrue(s.err().contains("wir-collect: --csv-columns key 'metrc' is not one of"), s.err());
        assertTrue(s.err().contains("usage:"), s.err());

        // Good ones reach the source: the spec normalised, the component trimmed; --layout long is the long layout.
        com.jmeterwebinsightreport.core.servermetrics.ServerSource mapped = WirCollect.collectionSource(WirCollect.parseArgs(
                concat(base, new String[] {"--csv", "m.csv", "--layout", "long", "--csv-columns",
                        "value=_value, metric=_measurement+_field ,time=_time", "--component", " orders-db "})));
        assertEquals("time=_time,metric=_measurement+_field,value=_value", mapped.csvColumnSpec());
        assertEquals("orders-db", mapped.csvComponent());
        com.jmeterwebinsightreport.core.servermetrics.ServerSource plain = WirCollect.collectionSource(
                WirCollect.parseArgs(concat(base, new String[] {"--csv", "m.csv"})));
        assertNull(plain.csvColumnSpec());
        assertNull(plain.csvComponent());

        // --help says what each does.
        s = new Streams();
        WirCollect.run(new String[] {"--help"}, s.outStream(), s.errStream(), Collections.<String, String>emptyMap());
        assertTrue(s.out().contains("  --csv-columns SPEC "), s.out());
        assertTrue(s.out().contains("metric=_measurement+_field"), s.out());
        assertTrue(s.out().contains("  --component ID "), s.out());
        assertTrue(WirCollect.USAGE.contains("--csv FILE [--from TOOL] [--layout wide [--columns MAP]] [--csv-columns SPEC]"
                + " [--component ID] [--time-zone ZONE]"), WirCollect.USAGE);
    }

    /**
     * An InfluxDB v2 annotated CSV of {@code orders-db}'s connections over plain.jtl's window, one row a
     * second, in two blocks whose headers differ: the second has a region tag and its columns in
     * another order. No component column: InfluxDB knows nothing of components.
     */
    private Path influxExport(String name) throws Exception {
        StringBuilder sb = new StringBuilder("#group,false,false,false,false,true,true\n"
                + "#datatype,string,long,dateTime:RFC3339,double,string,string\n"
                + "#default,_result,,,,,\n"
                + ",result,table,_time,_value,_field,host\n");
        for (int t = 0; t <= 24; t++) {
            sb.append(",,0,").append(java.time.Instant.ofEpochMilli(1_700_000_000_000L + t * 1000L))
                    .append(',').append(40 + t % 7).append(",connections.used.pct,pg-1\n");
        }
        sb.append("\n#group,false,false,true,false,false,true,false\n"
                + "#datatype,string,long,string,double,dateTime:RFC3339,string,string\n"
                + "#default,_result,,,,,,\n"
                + ",result,table,host,_value,_time,_field,region\n");
        for (int t = 25; t <= 48; t++) {
            sb.append(",,1,pg-1,").append(40 + t % 7).append(',')
                    .append(java.time.Instant.ofEpochMilli(1_700_000_000_000L + t * 1000L)).append(",connections.used.pct,east\n");
        }
        Path p = dir.resolve(name);
        Files.write(p, sb.toString().getBytes(StandardCharsets.UTF_8));
        return p;
    }

    @Test
    void anInfluxAnnotatedExportIsCollectedIntoTheComponentTheFlagNamesAndThePayloadSaysHow() throws Exception {
        Path annotations = dir.resolve("components-only.json");
        Files.write(annotations, ("{\"serverMetrics\":{\"components\":{\"orders-db\":{\"type\":\"postgres\"},"
                + "\"events\":{\"type\":\"kafka\"}},\"asserts\":[]}}").getBytes(StandardCharsets.UTF_8));
        Path csv = influxExport("influx.csv");
        File out = dir.resolve("influx.json").toFile();
        Streams s = new Streams();
        assertEquals(0, WirCollect.run(new String[] {"--jtl", PLAIN_JTL.getPath(), "--annotations", annotations.toString(),
                "--out", out.getPath(), "--csv", csv.toString(), "--csv-columns", "time=_time,value=_value,metric=_field,instance=host",
                "--component", "orders-db", "--step", "1s", "--no-wait"}, s.outStream(), s.errStream(),
                Collections.<String, String>emptyMap()), s.out() + s.err());
        assertTrue(s.out().contains("wir-collect: OK orders-db/connections.used.pct coverage=100%"), s.out());

        ServerMetricsPayload p = new ServerMetricsPayloadLoader()
                .read(out, RunIdentity.of(new JtlParser().parse(PLAIN_JTL, WirCollect.DEFAULT_TEST_NAME))).payload();
        assertNotNull(p);
        assertEquals("time=_time,metric=_field,instance=host,value=_value", p.getSources().get(0).getColumns());
        assertEquals("orders-db", p.getSources().get(0).getComponent());
        assertEquals(1, p.getSeries().size(), p.getSeries().toString());
        ServerMetricsPayload.SeriesRecord conns = p.getSeries().get(0);
        assertEquals("orders-db", conns.getComponent());
        assertEquals(Collections.singletonMap("instance", "pg-1"), conns.getInstances().get(0).getLabels());
        // Both blocks, one series: 49 points, the first block's first and the second block's last.
        List<ServerMetricsPayload.Point> pts = conns.getInstances().get(0).getPoints();
        assertEquals(49, pts.size());
        assertEquals(40.0, pts.get(0).getValue());
        assertEquals(1_700_000_048_000L, pts.get(48).getTs());
        assertEquals(40.0 + 48 % 7, pts.get(48).getValue());

        // A component the annotations do not declare would put every row where nothing asks: refused,
        // exit 1, nothing written.
        File typo = dir.resolve("typo.json").toFile();
        Streams t = new Streams();
        assertEquals(1, WirCollect.run(new String[] {"--jtl", PLAIN_JTL.getPath(), "--annotations", annotations.toString(),
                "--out", typo.getPath(), "--csv", csv.toString(), "--csv-columns", "time=_time,value=_value,metric=_field",
                "--component", "ordrs-db", "--no-wait"}, t.outStream(), t.errStream(), Collections.<String, String>emptyMap()));
        assertTrue(t.err().contains("wir-collect: --component 'ordrs-db' is not declared under serverMetrics.components"
                + " (declared: orders-db, events)"), t.err());
        assertFalse(typo.exists());

        // A plain long collection writes neither key on its source.
        File plain = dir.resolve("plain.json").toFile();
        assertEquals(0, WirCollect.run(new String[] {"--jtl", PLAIN_JTL.getPath(), "--annotations", annotations.toString(),
                "--out", plain.getPath(), "--csv", "../test-plans/server-catalogue/e27-metrics.csv", "--step", "1s", "--no-wait"},
                new Streams().outStream(), new Streams().errStream(), Collections.<String, String>emptyMap()));
        JsonNode source = new ObjectMapper().readTree(plain).get("sources").get(0);
        assertFalse(source.has("columns") || source.has("component"), source.toString());
    }

    @Test
    void aLongListOfUnmappedColumnsIsCutShort() {
        assertEquals("1 column not mapped to a component and metric: \"Free text\"",
                WirCollect.unmappedColumnsLine(Collections.singletonList("Free text")));
        List<String> many = new java.util.ArrayList<>();
        for (int i = 1; i <= 14; i++) {
            many.add("h" + i);
        }
        assertEquals("14 columns not mapped to a component and metric: \"h1\", \"h2\", \"h3\", \"h4\", \"h5\", \"h6\","
                + " \"h7\", \"h8\", \"h9\", \"h10\" and 4 more", WirCollect.unmappedColumnsLine(many));
        assertNull(WirCollect.unmappedColumnsLine(Collections.<String>emptyList()));
    }

    @Test
    void usageAndInputFaultsExitOneAndSayWhy() throws Exception {
        Streams s = new Streams();
        assertEquals(1, WirCollect.run(new String[] {"--jtl", "x"}, s.outStream(), s.errStream(),
                Collections.<String, String>emptyMap()));
        assertTrue(s.err().contains("--annotations is required"), s.err());
        assertTrue(s.err().contains("usage:"), s.err());

        s = new Streams();
        assertEquals(1, WirCollect.run(new String[] {"--jtl", dir.resolve("nope.jtl").toString(), "--annotations", "a",
                "--out", "o", "--recording", "r"}, s.outStream(), s.errStream(), Collections.<String, String>emptyMap()));
        assertTrue(s.err().contains("JTL does not exist"), s.err());

        // Annotations with no serverMetrics: nothing to collect is a usage error, not an empty payload.
        Path plain = dir.resolve("plain.json");
        Files.write(plain, "{\"testNotes\":\"n\"}".getBytes(StandardCharsets.UTF_8));
        s = new Streams();
        assertEquals(1, WirCollect.run(collect(PLAIN_JTL.getPath(), plain.toString(), dir.resolve("o.json").toString(),
                dir.resolve("rec")), s.outStream(), s.errStream(), Collections.<String, String>emptyMap()));
        assertTrue(s.err().contains("declares no serverMetrics.asserts and no component of a catalogue type"
                + " (postgres, kafka, redis, host-linux, aws-ec2, oracle, influxdb2, influxdb3, jvm, http-service,"
                + " kubernetes-pod, mysql) - nothing to collect"),
                s.err());

        Map<String, String> parsed = WirCollect.parseArgs(new String[] {"--jtl", "a", "--annotations", "b", "--out", "c",
                "--recording", "r", "--no-wait", "--env", "TEST"});
        assertEquals("TEST", parsed.get("env"));
        assertEquals("true", parsed.get("no-wait"));
        assertEquals("TEST", WirCollect.parseArgs(new String[] {"--jtl", "a", "--annotations", "b", "--out", "c",
                "--recording", "r", "--env=TEST"}).get("env"), "--key=value is the same option");

        // A misspelt option is refused, never kept: --test_name would hash the run under the
        // default name and the payload would be refused two steps later as another run's.
        s = new Streams();
        assertEquals(1, WirCollect.run(new String[] {"--jtl", PLAIN_JTL.getPath(), "--annotations", "a", "--out", "o",
                "--test_name", "Checkout"}, s.outStream(), s.errStream(), Collections.<String, String>emptyMap()));
        assertTrue(s.err().contains("unknown option --test_name"), s.err());
        assertTrue(s.err().contains("usage:"), s.err());
        assertThrows(IllegalArgumentException.class, () -> WirCollect.parseArgs(new String[] {"--jtl", "a",
                "--annotations", "b", "--out", "c", "--maxwait", "5m"}));
        assertThrows(IllegalArgumentException.class, () -> WirCollect.parseArgs(new String[] {"--jtl", "a",
                "--annotations", "b", "--out", "c", "--env", "A", "--env", "B"}), "given twice");
    }

    /** F-869: a token typed behind "Bearer" was printed, and the line stays in the build's log. Only its place is said. */
    @Test
    void aWordWhereNoneBelongsIsNeverRepeated() {
        String token = "eyMADEUP.aaa-bbb.ccc";
        String[][] typed = {
                {"after --prometheus-token-env", "--prometheus-token-env", "Bearer", token},
                {"after --prometheus-token-env", "--prometheus-token-env", "PROM_TOKEN", token},
                {"after --prometheus-token-env", "--prometheus-token-env", "=", token},
                {"after --prometheus-token-env", "--prometheus-token-env=PROM_TOKEN", token},
                {"after --out", "--jtl", "run.jtl", "--out", "o.json", token},
                {"after --out", "--out", "o.json", "prometheus-token-env=" + token},
                {"after --no-wait", "--no-wait", token},
                {"at the start", token},
                {"at the start", "-prometheus-token-env", token},
                {"at the start", "-H", "Authorization: Bearer " + token},
        };
        for (String[] line : typed) {
            Streams s = new Streams();
            assertEquals(1, WirCollect.run(java.util.Arrays.copyOfRange(line, 1, line.length), s.outStream(), s.errStream(),
                    Collections.<String, String>emptyMap()));
            assertTrue(s.err().startsWith("wir-collect: unexpected argument " + line[0]
                    + ": an option starts with --, and a value with a blank in it goes in quotes"), s.err());
            assertFalse((s.out() + s.err()).contains("MADEUP"), "the token stands on the console: " + s.err());
        }
    }

    /** F-869: an option and a value in one word. A word that has no such option is cut where the value begins. */
    @Test
    void anUnknownOptionIsNamedWithoutTheValueInItsWord() {
        String[][] typed = {
                {"--prometheus-token-env ...", "--prometheus-token-env Bearer eyMADEUP.aaa"},
                {"--prometheus-token-env:...", "--prometheus-token-env:eyMADEUP.aaa"},
                {"--prometheus-token", "--prometheus-token=eyMADEUP.aaa"},
        };
        for (String[] line : typed) {
            Streams s = new Streams();
            assertEquals(1, WirCollect.run(new String[] {line[1]}, s.outStream(), s.errStream(), Collections.<String, String>emptyMap()));
            assertFalse((s.out() + s.err()).contains("MADEUP"), "the token stands on the console: " + s.err());
            assertTrue(s.err().startsWith("wir-collect: unknown option " + line[0] + System.lineSeparator()), s.err());
        }
    }

    @Test
    void aClockOffsetIsASignedDurationAndReachesTheSource() {
        assertEquals(Long.valueOf(-30_000L), WirCollect.clockOffsetMillis("-30s"));
        assertEquals(Long.valueOf(2_500L), WirCollect.clockOffsetMillis("+2500ms"));
        assertEquals(Long.valueOf(60_000L), WirCollect.clockOffsetMillis("1m"));
        assertEquals(Long.valueOf(0L), WirCollect.clockOffsetMillis("0"));
        assertNull(WirCollect.clockOffsetMillis("-30"), "a bare number is ambiguous between s and ms");
        assertNull(WirCollect.clockOffsetMillis("soon"));
        String[] base = {"--jtl", "a", "--annotations", "b", "--out", "c", "--csv", "m.csv"};
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> WirCollect.parseArgs(
                concat(base, new String[] {"--clock-offset", "30"})));
        assertTrue(e.getMessage().startsWith("--clock-offset must be a signed duration"), e.getMessage());
        assertEquals(-30_000L, WirCollect.collectionSource(WirCollect.parseArgs(
                concat(base, new String[] {"--clock-offset", "-30s"}))).clockOffsetMs());
        assertEquals(0L, WirCollect.collectionSource(WirCollect.parseArgs(base)).clockOffsetMs());
    }

    /** The whole program over the goldens' run and a Prometheus address: its two streams and the payload it wrote, or none. */
    private String[] collectFrom(String address, String tokenVariable, Map<String, String> environment, int expectedExit)
            throws Exception {
        File out = dir.resolve("from-an-address.json").toFile();
        Files.deleteIfExists(out.toPath());
        String[] args = {"--jtl", PLAIN_JTL.getPath(), "--annotations", annotations(null).getPath(), "--out", out.getPath(),
                "--no-wait", "--prometheus-url", address};
        Streams s = new Streams();
        int exit = WirCollect.run(tokenVariable == null ? args
                : concat(args, new String[] {"--prometheus-token-env", tokenVariable}), s.outStream(), s.errStream(), environment);
        assertEquals(expectedExit, exit, s.out() + s.err());
        return new String[] {s.out(), s.err(),
                out.isFile() ? new String(Files.readAllBytes(out.toPath()), StandardCharsets.UTF_8) : null};
    }

    /** No piece of eight characters of the made-up secret is in any of the texts. */
    private static void assertNoPieceOf(String secret, String... texts) {
        for (String text : texts) {
            for (int i = 0; text != null && i + 8 <= secret.length(); i++) {
                assertFalse(text.contains(secret.substring(i, i + 8)), "a piece of the secret: " + text);
            }
        }
    }

    /** F-831: the token in the place of its variable's name, on the console and in the payload. */
    @Test
    void aTokenGivenAsTheVariablesNameIsInNoOutput() throws Exception {
        String secret = "marker-not.a_secret-orange-lamp";
        for (String[] w : new String[][] {
                collectFrom("http://127.0.0.1:9/api/v1", secret, Collections.emptyMap(), 0),
                collectFrom("http://127.0.0.1:9/api/v1?token=${secret." + secret + "}", null, Collections.emptyMap(), 0)}) {
            assertNoPieceOf(secret, w);
            assertTrue(String.join("\n", w).contains("names is not set"), String.join("\n", w));
        }
    }

    /** F-692, F-696: a request Java refuses was a stack trace that quoted the secret, exit 1 and no payload. */
    @Test
    void aRequestJavaRefusesIsAFailedSourceTheSecretOnNoSurface() throws Exception {
        String secret = "marker-not-a-secret-orange-lamp";
        Map<String, String> env = new java.util.LinkedHashMap<>();
        env.put("MARK", secret);
        env.put("PADDED", secret + "\r\n");
        env.put("BROKEN", secret + "\n" + secret);

        String[] underscore = collectFrom("http://some_host:48999/api/v1?token=${secret.MARK}", null, env, 0);
        assertNotNull(underscore[2], "the payload is written, the source FAILED");
        assertTrue(underscore[2].contains("http://some_host:48999/api/v1?token=*** cannot be asked"), underscore[2]);
        assertTrue(underscore[0].contains("wir-collect: FAILED bus/max(lag)"), underscore[0]);
        assertNoPieceOf(secret, underscore);

        String[] broken = collectFrom("http://127.0.0.1:9/api/v1", "BROKEN", env, 0);
        assertTrue(broken[2].contains("the bearer token in the environment variable BROKEN cannot be sent"), broken[2]);
        assertNoPieceOf(secret, broken);

        // Read from a file: the line break is not the token's, and the request is made as with the ordinary token.
        String[] padded = collectFrom("http://127.0.0.1:9/api/v1", "PADDED", env, 0);
        assertTrue(padded[2].contains(" failed: "), padded[2]);
        assertFalse(padded[2].contains("cannot be sent"), padded[2]);
        assertNoPieceOf(secret, padded);
    }

    /** F-696, the retest of F-731: a "/" in the password ends the authority, and the refusal of a login passed it by. */
    @Test
    void aLoginIsRefusedWhateverItsPasswordHolds() throws Exception {
        for (String password : new String[] {"orange-lamp-word", "orange/lamp-word", "orange?lamp-word", "orange#lamp-word",
                "orange@lamp/word-more"}) {
            String[] said = collectFrom("http://probe-user:" + password + "@127.0.0.1:9/api/v1", null,
                    Collections.<String, String>emptyMap(), 1);
            assertTrue(said[1].contains("--prometheus-url carries credentials (user:password@...)"), said[1]);
            assertNull(said[2], "nothing is written");
            assertNoPieceOf(password, said);
            assertFalse(said[1].contains("probe-user"), said[1]);
        }
    }

    private static String[] concat(String[] a, String[] b) {
        String[] out = java.util.Arrays.copyOf(a, a.length + b.length);
        System.arraycopy(b, 0, out, a.length, b.length);
        return out;
    }

    @Test
    void thePayloadIsWrittenWithLfOnEveryOs() throws Exception {
        com.jmeterwebinsightreport.core.servermetrics.collect.ServerMetricsPayload p =
                new com.jmeterwebinsightreport.core.servermetrics.collect.ServerMetricsPayload();
        p.setRunId("abcdef0123456789");
        String text = WirCollect.payloadText(p);
        assertFalse(text.contains("\r"), "a CR made the same collection a different file on Windows");
        assertTrue(text.startsWith("{\n  \"schema\" : "), text);
    }

    @Test
    void whereTheMetricsComeFromIsExactlyOneFlagAndCredentialsAreByReference() {
        // C8: the connection is the collector's to be told, never the file's.
        String[] base = {"--jtl", "a", "--annotations", "b", "--out", "c"};
        java.util.function.Function<String[], String> refusal = more -> {
            String[] args = new String[base.length + more.length];
            System.arraycopy(base, 0, args, 0, base.length);
            System.arraycopy(more, 0, args, base.length, more.length);
            return assertThrows(IllegalArgumentException.class, () -> WirCollect.parseArgs(args)).getMessage();
        };
        assertTrue(refusal.apply(new String[0]).contains("--prometheus-url URL, --recording DIR, or --csv FILE"));
        assertTrue(refusal.apply(new String[] {"--prometheus-url", "https://p/api/v1", "--recording", "r"})
                .contains("give one"));
        assertEquals("--recording and --csv are 2 places to fetch from - give one",
                refusal.apply(new String[] {"--recording", "r", "--csv", "m.csv"}));
        assertTrue(refusal.apply(new String[] {"--csv", " "}).contains("--csv needs a file"));
        assertTrue(refusal.apply(new String[] {"--recording", "r", "--prometheus-token-env", "T"})
                .contains("goes with --prometheus-url"));
        assertTrue(refusal.apply(new String[] {"--prometheus-url", "https://alice:pw@p/api/v1"})
                .contains("carries credentials"));
        assertTrue(refusal.apply(new String[] {"--prometheus-url", "https://p/api/v1?api_key=abc"})
                .contains("${secret.NAME}"));
        assertTrue(refusal.apply(new String[] {"--recording", "r", "--step", "15"}).contains("--step must be"));

        // ...and a good set becomes the collection's one source, named for every assert.
        Map<String, String> prom = WirCollect.parseArgs(new String[] {"--jtl", "a", "--annotations", "b", "--out", "c",
                "--prometheus-url", "https://p/api/v1?api_key=${secret.KEY}", "--prometheus-token-env", "PROM_TOKEN",
                "--step", "30s"});
        com.jmeterwebinsightreport.core.servermetrics.ServerSource s = WirCollect.collectionSource(prom);
        assertEquals(com.jmeterwebinsightreport.core.servermetrics.ServerSource.COLLECTION_ID, s.id());
        assertEquals(com.jmeterwebinsightreport.core.servermetrics.ServerSource.Type.PROMETHEUS, s.type());
        assertEquals(30_000L, s.stepMillis());
        assertEquals("PROM_TOKEN", s.authEnv().get("bearerTokenEnv"));
        com.jmeterwebinsightreport.core.servermetrics.ServerSource rec = WirCollect.collectionSource(
                WirCollect.parseArgs(new String[] {"--jtl", "a", "--annotations", "b", "--out", "c", "--recording", "rec/"}));
        assertEquals(com.jmeterwebinsightreport.core.servermetrics.ServerSource.Type.FILE, rec.type());
        assertEquals("rec/", rec.path(), "as typed: no local path is made absolute and published");
        assertEquals(com.jmeterwebinsightreport.core.servermetrics.ServerSource.DEFAULT_STEP_MILLIS, rec.stepMillis());
        com.jmeterwebinsightreport.core.servermetrics.ServerSource csv = WirCollect.collectionSource(
                WirCollect.parseArgs(new String[] {"--jtl", "a", "--annotations", "b", "--out", "c",
                        "--csv", "m.csv", "--step", "1s"}));
        assertEquals(com.jmeterwebinsightreport.core.servermetrics.ServerSource.Type.CSV, csv.type());
        assertEquals("m.csv", csv.path(), "as typed: no local path is made absolute and published");
        assertEquals(1_000L, csv.stepMillis());
    }

    /**
     * Every reader property -g and the GUI's Rebuild take (ReportRebuild.CSV_OPTIONS) is handed on
     * under a flag this collector accepts. PropertyCheckTest holds the property names; nothing held
     * the flags, and a flag renamed on either side would refuse every -g or Rebuild that sets it,
     * the Server tab reading REFUSED (Stage 6, the audit).
     */
    @Test
    void everyReaderPropertyReachesTheCollectorUnderAFlagItAccepts() {
        for (String[] option : com.jmeterwebinsightreport.report.exporter.ReportRebuild.CSV_OPTIONS) {
            assertTrue(option[1].startsWith("--"), option[1]);
            assertTrue(WirCollect.OPTIONS.contains(option[1].substring(2)),
                    "webinsight.report.servermetrics." + option[0] + " is passed as " + option[1]
                            + ", which wir-collect does not take");
        }
    }
    // -------------------------------------------------------------------------------------------
    // Spec 010: the rate window follows the scrape interval, and Prometheus's own is the default.

    /** Prometheus's /api/v1/targets answer: one active target per interval (null: one that reports none). */
    private static String targets(String... intervals) {
        StringBuilder active = new StringBuilder();
        for (String interval : intervals) {
            if (active.length() > 0) active.append(',');
            active.append("{\"labels\":{\"job\":\"j\"},\"health\":\"up\"")
                    .append(interval == null ? "" : ",\"scrapeInterval\":\"" + interval + "\"").append('}');
        }
        return "{\"status\":\"success\",\"data\":{\"activeTargets\":[" + active + "],\"droppedTargets\":[]}}";
    }

    /**
     * A Prometheus on 127.0.0.1: /api/v1/targets answers {@code targetsBody} with {@code targetsStatus}, and every
     * range query one instance at the step it asked for, over the window it asked for. What was asked is kept.
     */
    private static final class FakePrometheus implements AutoCloseable {
        final com.sun.net.httpserver.HttpServer server;
        final List<String> targetsAsked = Collections.synchronizedList(new java.util.ArrayList<String>());
        final List<String> queries = Collections.synchronizedList(new java.util.ArrayList<String>());
        final List<String> steps = Collections.synchronizedList(new java.util.ArrayList<String>());

        FakePrometheus(int targetsStatus, String targetsBody) throws Exception {
            server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/api/v1/targets", exchange -> {
                targetsAsked.add(String.valueOf(exchange.getRequestURI().getRawQuery()));
                respond(exchange, targetsStatus, targetsBody);
            });
            server.createContext("/api/v1/query_range", exchange -> {
                Map<String, String> q = new java.util.LinkedHashMap<>();
                for (String pair : exchange.getRequestURI().getRawQuery().split("&")) {
                    int eq = pair.indexOf('=');
                    q.put(pair.substring(0, eq), java.net.URLDecoder.decode(pair.substring(eq + 1), "UTF-8"));
                }
                queries.add(q.get("query"));
                steps.add(q.get("step"));
                String step = q.get("step");
                long stepSeconds = Math.max(1, step.endsWith("ms") ? Long.parseLong(step.substring(0, step.length() - 2)) / 1000
                        : Long.parseLong(step.substring(0, step.length() - 1)));
                long from = (long) Math.ceil(Double.parseDouble(q.get("start")));
                long to = (long) Math.floor(Double.parseDouble(q.get("end")));
                StringBuilder values = new StringBuilder();
                for (long t = from; t <= to; t += stepSeconds) {
                    if (values.length() > 0) values.append(',');
                    values.append('[').append(t).append(",\"5\"]");
                }
                respond(exchange, 200, "{\"status\":\"success\",\"data\":{\"resultType\":\"matrix\",\"result\":["
                        + "{\"metric\":{\"instance\":\"a\"},\"values\":[" + values + "]}]}}");
            });
            server.start();
        }

        private static void respond(com.sun.net.httpserver.HttpExchange exchange, int status, String body)
                throws java.io.IOException {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        }

        String url() {
            return "http://127.0.0.1:" + server.getAddress().getPort() + "/api/v1";
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }

    private static final String OWN_WINDOWED_QUERY = "sum(rate(http_requests_total[${rateWindow}]))";

    /** A postgres component (every catalogue metric collected) and a custom assert whose query writes the window. */
    private File windowedAnnotations() throws Exception {
        String json = "{\"serverMetrics\":{\"components\":{\"db\":{\"type\":\"postgres\",\"match\":\"instance=\\\"db-1:9187\\\"\"},"
                + "\"web\":{\"type\":\"custom\"}},\"asserts\":["
                + "{\"component\":\"db\",\"metric\":\"throughput.commits\",\"fail\":{\"gt\":1000000}},"
                + "{\"id\":\"reqs\",\"component\":\"web\",\"query\":\"" + OWN_WINDOWED_QUERY + "\",\"reduce\":{\"kind\":\"max\"},"
                + "\"fail\":{\"gt\":1000000}}]}}";
        Path p = dir.resolve("windowed-annotations.json");
        Files.write(p, json.getBytes(StandardCharsets.UTF_8));
        return p.toFile();
    }

    private Streams collectFrom(FakePrometheus prometheus, File out, String... more) throws Exception {
        String[] base = {"--jtl", PLAIN_JTL.getPath(), "--annotations", windowedAnnotations().getPath(),
                "--out", out.getPath(), "--prometheus-url", prometheus.url(), "--no-wait"};
        String[] all = new String[base.length + more.length];
        System.arraycopy(base, 0, all, 0, base.length);
        System.arraycopy(more, 0, all, base.length, more.length);
        Streams s = new Streams();
        assertEquals(0, WirCollect.run(all, s.outStream(), s.errStream(), Collections.<String, String>emptyMap()),
                s.out() + s.err());
        for (String line : (s.out() + s.err()).split("\n")) {
            assertTrue(line.chars().allMatch(c -> c < 128), "non-ASCII console line: " + line);
        }
        return s;
    }

    private static void everyRateQueryReads(FakePrometheus prometheus, String window) {
        assertFalse(prometheus.queries.isEmpty());
        for (String query : prometheus.queries) {
            assertFalse(query.contains("${"), query);
            if (query.contains("rate(")) {
                assertTrue(query.contains("[" + window + "]"), "asked " + query + ", not under [" + window + "]");
            }
        }
        assertTrue(prometheus.queries.contains(OWN_WINDOWED_QUERY.replace("${rateWindow}", window)), prometheus.queries.toString());
    }

    @Test
    void theScrapeIntervalPrometheusReportsSetsTheRateWindowAndTheDefaultStepAndTheReportJudgesUnderIt() throws Exception {
        File out = dir.resolve("read.json").toFile();
        try (FakePrometheus prometheus = new FakePrometheus(200, targets("1m", "1m"))) {
            Streams s = collectFrom(prometheus, out);
            assertTrue(s.out().contains("wir-collect: scrape interval 1m, read from Prometheus (2 targets) - rate window [4m],"
                    + " step 1m\n") || s.out().contains("step 1m\r\n"), s.out());
            assertEquals(Collections.singletonList("state=active"), prometheus.targetsAsked, "asked once, active targets only");
            everyRateQueryReads(prometheus, "4m");
            assertEquals(Collections.singleton("60s"), new java.util.HashSet<>(prometheus.steps), "the step is the scrape interval");
        }
        JsonNode payload = new ObjectMapper().readTree(out);
        assertEquals("4m", payload.get("rateWindow").asText());
        assertEquals(60_000L, payload.get("sources").get(0).get("stepMillis").asLong());
        assertEquals("asked", payload.get("sources").get(0).get("stepFrom").asText());

        // The report maps the file under the window the payload records, so both asserts find their series.
        ReportData run = new JtlParser().parse(PLAIN_JTL, WirCollect.DEFAULT_TEST_NAME);
        ServerMetricsPayloadLoader.Result loaded = new ServerMetricsPayloadLoader().read(out, RunIdentity.of(run));
        assertNull(loaded.problem());
        com.jmeterwebinsightreport.report.gate.ServerGateEvaluation judged =
                com.jmeterwebinsightreport.report.gate.ServerGateEvaluation.of(
                        new com.jmeterwebinsightreport.report.annotation.AnnotationLoader().read(windowedAnnotations()).annotations(),
                        loaded.payload(), run);
        assertEquals(2, judged.results().size());
        for (com.jmeterwebinsightreport.core.servermetrics.KpiResult r : judged.results()) {
            assertEquals(com.jmeterwebinsightreport.core.assertion.AssertionStatus.PASS, r.status(),
                    r.kpi().id() + " " + r.notJudged() + " " + r.notJudgedDetail());
            assertTrue(r.kpi().query().contains("[4m]"), r.kpi().query());
        }
    }

    /** Code review 2026-12-12 (1.3): the most common interval, not one slow unrelated target's. */
    @Test
    void targetsThatDisagreeTakeTheMostCommonIntervalAndNameTheSlowerOnes() throws Exception {
        try (FakePrometheus prometheus = new FakePrometheus(200, targets("15s", "15s", "15s", "5m"))) {
            Streams s = collectFrom(prometheus, dir.resolve("mostly.json").toFile());
            assertTrue(s.out().contains("wir-collect: scrape interval 15s, the most common of 4 targets (15s x3, 5m x1)"
                    + " - rate window [1m], step 15s"), s.out());
            assertTrue(s.out().contains("wir-collect: WARNING 1 target scrapes every 5m, slower than 15s - a rate over [1m]"
                    + " spans fewer than four of its scrapes; give --scrape-interval 5m if an assert reads it"), s.out());
            everyRateQueryReads(prometheus, "1m");
            assertEquals(Collections.singleton("15s"), new java.util.HashSet<>(prometheus.steps));
        }
        try (FakePrometheus prometheus = new FakePrometheus(200, targets("15s", "1m"))) {
            Streams s = collectFrom(prometheus, dir.resolve("tie.json").toFile());
            assertTrue(s.out().contains("wir-collect: scrape interval 1m, the most common of 2 targets (15s x1, 1m x1;"
                    + " a tie goes to the slower) - rate window [4m], step 1m"), s.out());
            assertFalse(s.out().contains("WARNING"), "no target is slower than the interval taken: " + s.out());
            everyRateQueryReads(prometheus, "4m");
        }
    }

    /** Code review 2026-12-12 (1.2): a coarse step widens the window to one step and one scrape, as Grafana's does. */
    @Test
    void aStepCoarserThanThreeScrapesWidensTheRateWindowToOneStepAndOneScrape() throws Exception {
        File out = dir.resolve("coarse.json").toFile();
        try (FakePrometheus prometheus = new FakePrometheus(200, targets("15s"))) {
            Streams s = collectFrom(prometheus, out, "--step", "5m");
            assertTrue(s.out().contains("wir-collect: scrape interval 15s, read from Prometheus (1 target) - rate window"
                    + " [315s], step 5m (given)"), s.out());
            everyRateQueryReads(prometheus, "315s");
        }
        assertEquals("315s", new ObjectMapper().readTree(out).get("rateWindow").asText());
    }

    /**
     * Code review 2026-12-12 (1.1): with no --step, a run longer than 11,000 scrape intervals is asked at the smallest
     * whole-second step Prometheus answers, and the console says why. Before, every series of such a run FAILED.
     */
    @Test
    void aRunLongerThanElevenThousandScrapeIntervalsIsAskedAtTheSmallestStepThatFits() throws Exception {
        Path jtl = dir.resolve("thirteen-hours.jtl");
        String header = "timeStamp,elapsed,label,responseCode,responseMessage,threadName,dataType,success,failureMessage,"
                + "bytes,sentBytes,grpThreads,allThreads,URL,Latency,IdleTime,Connect\n";
        long start = 1_700_000_000_000L;
        Files.write(jtl, (header + start + ",100,GET /a,200,OK,T 1-1,text,true,,800,220,1,1,null,90,0,2\n"
                + (start + 13 * 3_600_000L) + ",100,GET /a,200,OK,T 1-1,text,true,,800,220,1,1,null,90,0,2\n")
                .getBytes(StandardCharsets.UTF_8));
        Path annotations = dir.resolve("one-query.json");
        Files.write(annotations, ("{\"serverMetrics\":{\"components\":{\"web\":{\"type\":\"custom\"}},\"asserts\":["
                + "{\"id\":\"reqs\",\"component\":\"web\",\"query\":\"" + OWN_WINDOWED_QUERY + "\","
                + "\"reduce\":{\"kind\":\"max\"},\"fail\":{\"gt\":1000000}}]}}").getBytes(StandardCharsets.UTF_8));
        File out = dir.resolve("long.json").toFile();
        try (FakePrometheus prometheus = new FakePrometheus(200, targets("4s"))) {
            Streams s = new Streams();
            assertEquals(0, WirCollect.run(new String[]{"--jtl", jtl.toString(), "--annotations", annotations.toString(),
                    "--out", out.getPath(), "--prometheus-url", prometheus.url(), "--no-wait"},
                    s.outStream(), s.errStream(), Collections.<String, String>emptyMap()), s.out() + s.err());
            assertTrue(s.out().contains("wir-collect: scrape interval 4s, read from Prometheus (1 target) - rate window"
                    + " [16s], step 5s (at 4s the run is 11700 steps, and Prometheus answers at most 11000)"), s.out());
            assertEquals(Collections.singleton("5s"), new java.util.HashSet<>(prometheus.steps));
        }
        JsonNode payload = new ObjectMapper().readTree(out);
        assertEquals(5_000L, payload.get("sources").get(0).get("stepMillis").asLong());
        assertEquals("16s", payload.get("rateWindow").asText());
        assertEquals("OK", payload.get("sources").get(0).get("status").asText(), payload.toString());
    }

    @Test
    void aScrapeIntervalPrometheusCannotSayKeepsFifteenSecondsAndSaysWhy() throws Exception {
        File out = dir.resolve("unread.json").toFile();
        try (FakePrometheus prometheus = new FakePrometheus(200,
                "{\"status\":\"success\",\"data\":{\"activeTargets\":[],\"droppedTargets\":[]}}")) {
            Streams s = collectFrom(prometheus, out);
            assertTrue(s.out().contains("wir-collect: scrape interval not read from Prometheus (it has no active target)"
                    + " - keeping 15s: rate window [1m], step 15s"), s.out());
            everyRateQueryReads(prometheus, "1m");
            assertEquals(Collections.singleton("15s"), new java.util.HashSet<>(prometheus.steps));
        }
        assertFalse(new ObjectMapper().readTree(out).has("rateWindow"), "the default window is not recorded");
        try (FakePrometheus prometheus = new FakePrometheus(404, "404 page not found")) {
            Streams s = collectFrom(prometheus, dir.resolve("old.json").toFile());
            assertTrue(s.out().contains("wir-collect: scrape interval not read from Prometheus ("), s.out());
            assertTrue(s.out().contains("404"), s.out());
            assertTrue(s.out().contains(") - keeping 15s: rate window [1m], step 15s"), s.out());
        }
    }

    @Test
    void aGivenScrapeIntervalSkipsTheRequestAndAGivenWindowOrStepWins() throws Exception {
        File out = dir.resolve("given.json").toFile();
        try (FakePrometheus prometheus = new FakePrometheus(200, targets("1m"))) {
            Streams s = collectFrom(prometheus, out, "--scrape-interval", "30s");
            assertTrue(s.out().contains("wir-collect: scrape interval 30s, given - rate window [2m], step 30s"), s.out());
            assertTrue(prometheus.targetsAsked.isEmpty(), "a given --scrape-interval asks Prometheus nothing");
            everyRateQueryReads(prometheus, "2m");
            assertEquals(Collections.singleton("30s"), new java.util.HashSet<>(prometheus.steps));
        }
        assertEquals("2m", new ObjectMapper().readTree(out).get("rateWindow").asText());

        File both = dir.resolve("both.json").toFile();
        try (FakePrometheus prometheus = new FakePrometheus(200, targets("1m"))) {
            Streams s = collectFrom(prometheus, both, "--scrape-interval", "30s", "--rate-window", "5m", "--step", "15s");
            assertTrue(s.out().contains("wir-collect: scrape interval 30s, given - rate window [5m] (given), step 15s (given)"),
                    s.out());
            everyRateQueryReads(prometheus, "5m");
            assertEquals(Collections.singleton("15s"), new java.util.HashSet<>(prometheus.steps));
        }
        assertEquals("5m", new ObjectMapper().readTree(both).get("rateWindow").asText());

        // A window and a step both given leave nothing to read the interval for.
        try (FakePrometheus prometheus = new FakePrometheus(200, targets("1m"))) {
            Streams s = collectFrom(prometheus, dir.resolve("window.json").toFile(), "--rate-window", "90s", "--step", "15s");
            assertTrue(prometheus.targetsAsked.isEmpty(), prometheus.targetsAsked.toString());
            assertTrue(s.out().contains("wir-collect: rate window [90s] (given), step 15s (given)"), s.out());
            everyRateQueryReads(prometheus, "90s");
        }
    }

    @Test
    void aRecordingIsReplayedUnderTheWindowItWasRecordedAt() throws Exception {
        ReportData run = new JtlParser().parse(PLAIN_JTL, WirCollect.DEFAULT_TEST_NAME);
        long start = run.getMetadata().getStartTime().toEpochMilli();
        long end = run.getMetadata().getEndTime().toEpochMilli();
        Path recordings = dir.resolve("rec60");
        Files.createDirectories(recordings);
        Files.write(recordings.resolve(FileSource.filenameFor("rate(x[4m])")),
                matrix(start / 1000 - 1, 1, (int) ((end - start) / 1000) + 3).getBytes(StandardCharsets.UTF_8));
        Path file = dir.resolve("recorded.json");
        Files.write(file, ("{\"serverMetrics\":{\"components\":{\"bus\":{\"type\":\"custom\"}},\"asserts\":[{\"id\":\"x\","
                + "\"component\":\"bus\",\"query\":\"rate(x[${rateWindow}])\",\"reduce\":{\"kind\":\"max\"},\"fail\":{\"gt\":1000}}]}}")
                .getBytes(StandardCharsets.UTF_8));

        Streams at60 = new Streams();
        assertEquals(0, WirCollect.run(collect(PLAIN_JTL.getPath(), file.toString(), dir.resolve("r60.json").toString(),
                recordings, "--scrape-interval", "60s"), at60.outStream(), at60.errStream(),
                Collections.<String, String>emptyMap()), at60.out() + at60.err());
        assertTrue(at60.out().contains("wir-collect: scrape interval 1m, given - rate window [4m]\n")
                || at60.out().contains("rate window [4m]\r\n"), at60.out());
        assertTrue(at60.out().contains("wir-collect: OK bus/rate(x[4m])"), at60.out());

        // Not told, the collector asks for the 15 s default's [1m], which was never recorded.
        Streams plain = new Streams();
        assertEquals(0, WirCollect.run(collect(PLAIN_JTL.getPath(), file.toString(), dir.resolve("r15.json").toString(),
                recordings), plain.outStream(), plain.errStream(), Collections.<String, String>emptyMap()));
        assertTrue(plain.out().contains("wir-collect: EMPTY bus/rate(x[1m])"), plain.out());
        assertFalse(plain.out().contains("rate window"), "nothing given, nothing to say off Prometheus: " + plain.out());
    }

    private static final String DEADLOCKS = "sum by (instance) (increase(pg_stat_database_deadlocks{env=\"EU\"}";

    /** Collects one assert on deadlocks, for which no data is a PASS, from what is recorded; the report's verdict line. */
    private String deadlocksJudgedFrom(String recordedQuery, String value, String scrape, Streams said) throws Exception {
        ReportData run = new JtlParser().parse(PLAIN_JTL, WirCollect.DEFAULT_TEST_NAME);
        long start = run.getMetadata().getStartTime().toEpochMilli() / 1000;
        long end = run.getMetadata().getEndTime().toEpochMilli() / 1000;
        Path work = Files.createTempDirectory(dir, "deadlocks");
        Path recordings = Files.createDirectories(work.resolve("rec"));
        Files.writeString(recordings.resolve(FileSource.filenameFor(recordedQuery)),
                matrix(start - 1, 1, (int) (end - start) + 3).replaceAll("\"1\\d\\d\"]", '"' + value + "\"]"));
        Path file = Files.writeString(work.resolve("annotations.json"), "{\"serverMetrics\":{\"environments\":{\"EU\":"
                + "{}},\"defaultEnv\":\"EU\",\"components\":{\"db\":{\"type\":\"postgres\","
                + "\"match\":\"env=\\\"${env.name}\\\"\"}},\"asserts\":[{\"id\":\"dl\",\"component\":\"db\","
                + "\"metric\":\"deadlocks\",\"whenNoData\":\"pass\",\"fail\":{\"gt\":0}}]}}");
        Path payload = work.resolve("payload.json");
        assertEquals(0, WirCollect.run(collect(PLAIN_JTL.getPath(), file.toString(), payload.toString(), recordings,
                "--scrape-interval", scrape), said.outStream(), said.errStream(), Collections.<String, String>emptyMap()),
                said.out() + said.err());
        ReportConfiguration config = new ReportConfiguration();
        config.setOutputDirectory(work.toFile());
        config.setReportTitle(WirCollect.DEFAULT_TEST_NAME);
        config.setAnnotationsFile(file.toFile());
        config.setServerMetricsFile(payload.toFile());
        ReportArtifacts report = ReportRebuild.generateAndAnnounce(config, run, null, said.outStream(), null);
        return report.verdictLine().substring(report.verdictLine().indexOf("Server db: "));
    }

    /**
     * Version 5.2.1 asked for a count per minute without dividing it by its window. A recording of it holds the metric
     * under a text nobody asks for any more; "no data" would be wrong, and a PASS where no data is one.
     */
    @Test
    void aCountRecordedByAnEarlierVersionIsNotJudgedAndNeverPassesAsNoData() throws Exception {
        String[][] earlier = {{"60s", "[4m])"}, {"5s", "[20s])"}};
        for (String[] e : earlier) {
            Streams said = new Streams();
            assertEquals("Server db: NOT JUDGED - 1 declared, 1 not judged",
                    deadlocksJudgedFrom(DEADLOCKS + e[1] + ")", "2", e[0], said), said.out());
            assertTrue(said.out().contains("record it again"), "says what to do: " + said.out());
        }
        // Recorded again, it is judged; at 15 s an earlier recording is what is asked for still.
        assertEquals("Server db: FAIL - 1 declared, 1 failed",
                deadlocksJudgedFrom(DEADLOCKS + "[4m]) * 60 / 240)", "2", "60s", new Streams()));
        assertEquals("Server db: FAIL - 1 declared, 1 failed",
                deadlocksJudgedFrom(DEADLOCKS + "[1m]))", "2", "15s", new Streams()));
        // Nothing recorded under either text is no data, which this assert reads as a PASS.
        assertEquals("Server db: PASS - 1 declared, 1 passed",
                deadlocksJudgedFrom("up", "2", "60s", new Streams()));
    }

    @Test
    void theScrapeIntervalAndTheRateWindowAreFlagsWithTheirOwnRefusals() {
        String[] base = {"--jtl", "a", "--annotations", "b", "--out", "c", "--prometheus-url", "https://p/api/v1"};
        java.util.function.Function<String[], String> refusal = more -> {
            String[] args = new String[base.length + more.length];
            System.arraycopy(base, 0, args, 0, base.length);
            System.arraycopy(more, 0, args, base.length, more.length);
            return assertThrows(IllegalArgumentException.class, () -> WirCollect.parseArgs(args)).getMessage();
        };
        String scrape = "--scrape-interval must be a duration such as \"30s\", \"2m\", \"500ms\" or \"1h\" - how often"
                + " Prometheus scrapes the servers (default: read from Prometheus, else 15s)";
        assertEquals(scrape, refusal.apply(new String[] {"--scrape-interval", "15"}));
        assertEquals(scrape, refusal.apply(new String[] {"--scrape-interval", "0s"}));
        String window = "--rate-window must be a Prometheus duration such as 1m, 90s or 2m30s - the range every"
                + " rate query reads (default: four scrape intervals)";
        assertEquals(window, refusal.apply(new String[] {"--rate-window", "1.5m"}));
        assertEquals(window, refusal.apply(new String[] {"--rate-window", "0s"}));
        assertEquals(window, refusal.apply(new String[] {"--rate-window", "4 minutes"}));
        Map<String, String> good = WirCollect.parseArgs(new String[] {"--jtl", "a", "--annotations", "b", "--out", "c",
                "--prometheus-url", "https://p/api/v1", "--scrape-interval", "1.5m", "--rate-window", "2m30s"});
        assertEquals("1.5m", good.get("scrape-interval"));
        assertEquals("2m30s", good.get("rate-window"));

        String help = WirCollect.help("jmeter-web-insight-report-4.12.0.jar");
        assertTrue(help.contains("  --scrape-interval DURATION\n"), help);
        assertTrue(help.contains("  --rate-window DURATION\n"), help);
        assertTrue(WirCollect.USAGE.contains(" [--scrape-interval 15s] [--rate-window 1m]"), WirCollect.USAGE);
        // -g and the GUI's Rebuild hand both on under these flags.
        List<String> pairs = new java.util.ArrayList<>();
        for (String[] option : com.jmeterwebinsightreport.report.exporter.ReportRebuild.CSV_OPTIONS) {
            pairs.add(option[0] + "=" + option[1]);
        }
        assertTrue(pairs.contains("scrapeinterval=--scrape-interval"), pairs.toString());
        assertTrue(pairs.contains("ratewindow=--rate-window"), pairs.toString());
    }
}
