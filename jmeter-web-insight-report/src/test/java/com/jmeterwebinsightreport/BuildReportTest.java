package com.jmeterwebinsightreport;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jmeterwebinsightreport.core.parser.JtlParser;
import com.jmeterwebinsightreport.core.rundata.RunDataWriter;
import com.jmeterwebinsightreport.core.rundata.RunHeader;
import com.jmeterwebinsightreport.core.rundata.RunSample;
import com.jmeterwebinsightreport.core.util.RunIdentity;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@code build-report}, the report with no JMeter (spec 001, contracts/build-report-cli.md, task T013). */
class BuildReportTest {

    private static final File PLAIN = new File("../test-plans/goldens/plain.jtl");
    private static final long T = 1_700_000_000_000L;

    @TempDir
    Path tmp;

    private final ByteArrayOutputStream outBytes = new ByteArrayOutputStream();
    private final ByteArrayOutputStream errBytes = new ByteArrayOutputStream();

    private int run(String... args) {
        return BuildReport.run(args, new PrintStream(outBytes, true, StandardCharsets.UTF_8),
                new PrintStream(errBytes, true, StandardCharsets.UTF_8), Map.of());
    }

    private String err() {
        return errBytes.toString(StandardCharsets.UTF_8);
    }

    /** The goldens' JTL as JMeter run data, written through the JTL parser's tap. */
    private File jmeterRunData(String testName) throws IOException {
        return jmeterRunData(PLAIN, testName);
    }

    private File jmeterRunData(File results, String testName) throws IOException {
        File f = tmp.resolve("plain-run-data.jsonl.gz").toFile();
        JtlParser parser = new JtlParser();
        try (RunDataWriter w = new RunDataWriter(f, new RunHeader(RunHeader.TOOL_JMETER, "5.6.3", testName))) {
            parser.setSampleTap(s -> {
                try {
                    w.sample(s);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
            parser.parse(results, testName);
        }
        return f;
    }

    /**
     * F-290: three runs of one JMeter in one file, 5, 5 and 1 threads, on a laptop that has another name in the office.
     * They never ran together, so the rule "fail below 7" fails, and the build with it.
     */
    @Test
    void runsOfOneJMeterUnderTwoNamesOfItsComputerAreNotAddedUp() throws Exception {
        List<String> rows = new ArrayList<>(List.of("timeStamp,elapsed,label,responseCode,threadName,success,allThreads,Hostname"));
        String[] names = {"laptop", "laptop.office.example", "laptop"};
        int[] threads = {5, 5, 1};
        for (int i = 0; i < 3; i++) {
            for (int row = 0; row < 50 * threads[i]; row++) {
                rows.add((T + i * 600_000L + row / threads[i] * 100) + ",100,GET /a,200,Users 1-" + (row % threads[i] + 1)
                        + ",true," + threads[i] + "," + names[i]);
            }
        }
        File results = Files.write(tmp.resolve("three-runs.jtl"), rows).toFile();
        File rule = Files.writeString(tmp.resolve("load-applied.json"), "{\"version\": \"1.0\", \"assertions\": [{\"id\": \"load-applied\", "
                + "\"target\": {\"scope\": \"overall\"}, \"metric\": \"maxThreads\", \"fail\": {\"lt\": 7}}]}").toFile();
        File out = tmp.resolve("three-runs").toFile();
        assertEquals(1, run("--run-data", jmeterRunData(results, "three runs").getPath(), "--out", out.getPath(),
                "--annotations", rule.getPath(), "--property", "webinsight.report.failonassert=true"), "the exit code: " + err());
        assertEquals("FAIL", json(out).get("assertions").get(0).get("status").asText(), "fail lt 7");
        assertEquals(5, new JtlParser().parse(results, "three runs").getMetadata().getTotalThreads(), "from the results file");
    }

    /**
     * Engines of 3 and 4 threads with a request every 10 s, the second one's always 5 s after the first one's. They read
     * the busiest engine's 4, so the rule "fail above 6" passed, and the build with it.
     */
    @Test
    void enginesWhoseRareRequestsNeverMeetAreAddedUp() throws Exception {
        List<String> rows = new ArrayList<>(List.of("timeStamp,elapsed,label,responseCode,threadName,success,allThreads,Hostname"));
        for (int i = 0; i < 180; i++) {
            for (int thread = 1; thread <= 7; thread++) {
                boolean first = thread <= 3;
                rows.add((T + i * 10_000L + (first ? 0 : 5000)) + ",100,GET /a,200,Users 1-" + (first ? thread : thread - 3)
                        + ",true," + (first ? "3,load-1" : "4,load-2"));
            }
        }
        File results = Files.write(tmp.resolve("rare.jtl"), rows).toFile();
        File rule = Files.writeString(tmp.resolve("not-more-than-six.json"), "{\"version\": \"1.0\", \"assertions\": [{\"id\": \"at-most-six\", "
                + "\"target\": {\"scope\": \"overall\"}, \"metric\": \"maxThreads\", \"fail\": {\"gt\": 6}}]}").toFile();
        File out = tmp.resolve("rare").toFile();
        assertEquals(1, run("--run-data", jmeterRunData(results, "rare requests").getPath(), "--out", out.getPath(),
                "--annotations", rule.getPath(), "--property", "webinsight.report.failonassert=true"), "the exit code: " + err());
        assertEquals("FAIL", json(out).get("assertions").get(0).get("status").asText(), "fail gt 6");
    }

    /** A small k6 run: one group pass with two requests, one failed. */
    private File k6RunData() throws IOException {
        File f = tmp.resolve("k6-run-data.jsonl").toFile();
        RunHeader h = new RunHeader("k6", "2.4.0", "checkout - DEV #7 (k6)");
        h.notMeasured.add("bytes");
        try (RunDataWriter w = new RunDataWriter(f, h)) {
            RunSample pass = new RunSample();
            pass.id = "t1";
            pass.kind = RunSample.Kind.TRANSACTION;
            pass.name = "Complete Checkout Flow";
            pass.start = T;
            pass.wallTime = 1000L;
            w.sample(pass);
            RunSample login = new RunSample("Login", T, 40, true);
            login.parent = "t1";
            login.code = "200";
            w.sample(login);
            RunSample pay = new RunSample("Pay", T + 100, 120, false);
            pay.parent = "t1";
            pay.code = "500";
            w.sample(pay);
        }
        return f;
    }

    private JsonNode json(File dir) throws IOException {
        return new ObjectMapper().readTree(new File(dir, "web-insight-report.json"));
    }

    /**
     * The plans audit (17 Dec 2026), F-058: a line WIR writes on the console joins its parts with " - ", never an em
     * dash, which a Windows console writes as byte 0x97. An asserts file that does not exist and one that cannot be
     * read, client and server, are the reasons the audit's probes found on WIR 5.2.0.
     */
    @Test
    void theConsoleLinesOfAMissingOrUnreadableAssertsFileCarryNoEmDash() throws Exception {
        File runData = jmeterRunData("plain");
        File missing = tmp.resolve("no-such-asserts.json").toFile();
        File unreadable = tmp.resolve("unreadable.json").toFile();
        Files.writeString(unreadable.toPath(), "{\"assertions\": [", StandardCharsets.UTF_8);
        String[][] cases = {
            {"--annotations", missing.getPath(), "CONFIG ERROR - the annotations file does not exist: "},
            {"--annotations", unreadable.getPath(), "CONFIG ERROR - the annotations file could not be read: "},
            // The server file's reason is in the report and the JSON; the console counts it
            {"--serverasserts", missing.getPath(), "SERVER NOT JUDGED - 1 server check(s) never ran"},
            {"--serverasserts", unreadable.getPath(), "SERVER NOT JUDGED - 1 server check(s) never ran"},
        };
        int n = 0;
        for (String[] c : cases) {
            outBytes.reset();
            errBytes.reset();
            run("--run-data", runData.getPath(), "--out", tmp.resolve("console-" + n++).toString(), c[0], c[1]);
            String console = outBytes.toString(StandardCharsets.UTF_8) + err();
            assertTrue(console.contains(c[2]), c[0] + " " + c[1] + ":\n" + console);
            assertFalse(console.contains("—"), c[0] + " " + c[1] + " printed an em dash:\n" + console);
        }
    }

    /** The server data a run names and cannot use, with no assert that needs it: nothing said it here at all (F-180). */
    @Test
    void serverDataThatCannotBeUsedIsSaidOnce() throws Exception {
        File missing = tmp.resolve("no-such.csv").toFile();
        File unreadable = Files.writeString(tmp.resolve("broken.json"), "{\"schema\": ").toFile();
        for (File file : new File[] {missing, unreadable}) {
            assertEquals(0, run("--run-data", jmeterRunData("plain").getPath(), "--out",
                    tmp.resolve("without-" + file.getName()).toString(), "--servermetrics", file.getPath()), err());
            List<String> lines = err().lines().filter(l -> l.contains(file.getPath())).collect(Collectors.toList());
            assertEquals(1, lines.size(), err());
            assertTrue(lines.get(0).startsWith("WEB-INSIGHT-REPORT: WARNING - the server-metrics payload "), lines.get(0));
        }
    }

    /** F-180: a value that is ignored is said on the console, once, and by the same marker as on jmeter -g. */
    @Test
    void everyIgnoredValueIsSaidOnce() throws Exception {
        String[][] given = {
            {"webinsight.report.externaldata", "yes"}, {"webinsight.report.externaldata.threshold", "0"},
            {"webinsight.apdex.threshold", "fast"}, {"webinsight.compare.p95.threshold", "abc"},
            {"webinsight.report.junit", "yes"}, {"webinsight.report.rampup", "ten"},
            {"webinsight.report.failonerror", "yes"}, {"webinsight.report.failonassert", "1"},
            {"webinsight.report.server.failonerror", "on"}, {"webinsight.report.server.minimumpoints", "many"},
            {"webinsight.report.titel", "x"}, {"webinsight.report.filename", "../escape.html"},
        };
        List<String> args = new ArrayList<>(List.of("--run-data", jmeterRunData("plain").getPath(),
                "--out", tmp.resolve("ignored").toString(), "--baseline", "../test-plans/goldens/baseline.jtl"));
        for (String[] g : given) {
            args.addAll(List.of("--property", g[0] + "=" + g[1]));
        }
        assertEquals(0, run(args.toArray(new String[0])), err());
        for (String[] g : given) {
            String named = g[0].endsWith(".filename") ? "report filename" : g[0];
            List<String> lines = err().lines().filter(l -> l.matches(".*\\Q" + named + "\\E(?!\\.).*"))
                    .collect(Collectors.toList());
            assertEquals(1, lines.size(), g[0] + " in:\n" + err());
            assertTrue(lines.get(0).startsWith("WEB-INSIGHT-REPORT: WARNING - "), lines.get(0));
        }
    }

    /** F-180: the same for a baseline: no Compare tab, and the console said nothing of why. The exit code stays. */
    @Test
    void aBaselineThatCannotBeUsedIsSaidOnce() throws Exception {
        File missing = tmp.resolve("no-such.jtl").toFile();
        File text = Files.writeString(tmp.resolve("text.jtl"), "not a results file\n").toFile();
        for (File file : new File[] {missing, text}) {
            errBytes.reset();
            assertEquals(0, run("--run-data", jmeterRunData("plain").getPath(), "--out",
                    tmp.resolve("base-" + file.getName()).toString(), "--baseline", file.getPath()), err());
            assertEquals(1, err().lines().count(), err());
            assertTrue(err().startsWith("WEB-INSIGHT-REPORT: WARNING - Baseline "), err());
            assertTrue(err().contains(file.getName()), err());
        }
    }

    /**
     * F-835: three of WIR's settings do nothing here, though the help said "any webinsight.* setting": nothing said so.
     * One line each, with what to use instead, and the report as without them.
     */
    @Test
    void theThreeSettingsThatDoNothingHereAreEachSaidOnce() throws Exception {
        String runData = jmeterRunData("plain").getPath();
        Path out = tmp.resolve("said");
        String[] settings = {"--property", "webinsight.report.rundata=true", "--property",
                "webinsight.report.output=" + tmp.resolve("elsewhere"), "--property", "webinsight.error.body.maxsize=10"};
        assertEquals(0, run(with(settings, "--run-data", runData, "--out", out.toString())), err());
        List<String> lines = err().lines().collect(Collectors.toList());
        assertEquals(3, lines.size(), err());
        for (String line : lines) {
            assertTrue(line.startsWith("WEB-INSIGHT-REPORT: WARNING - "), line);
            assertTrue(line.contains(" does nothing on build-report: "), line);
        }
        assertTrue(err().contains("webinsight.report.rundata") && err().contains("--run-data"), err());
        assertTrue(err().contains("webinsight.report.output") && err().contains("--out"), err());
        assertTrue(err().contains("webinsight.error.body.maxsize"), err());
        assertFalse(Files.exists(tmp.resolve("elsewhere")));

        // A shared properties file that asks for nothing is not warned about
        errBytes.reset();
        File shared = Files.writeString(tmp.resolve("run.properties"), "webinsight.report.rundata=false\n"
                + "webinsight.report.output=\nwebinsight.error.body.maxsize=\n").toFile();
        assertEquals(0, run("--run-data", runData, "--out", out.toString(), "--properties", shared.getPath()), err());
        assertEquals("", err());
        for (String name : new String[] {"webinsight.report.rundata", "webinsight.report.output", "webinsight.error.body.maxsize"}) {
            assertTrue(BuildReport.help().contains(name), "the help names " + name);
        }
    }

    /** With k6's own files the run data is really missing, and the option that writes it is the one to name. */
    @Test
    void withK6sFilesTheRunDataSettingNamesTheOptionThatWritesIt() throws Exception {
        File k6 = new File("../test-plans/run-data/K1/results.csv.gz");
        assertTrue(k6.isFile(), "the committed k6 run");
        String[] k6Run = {"--from", "k6", "--k6-results", k6.getPath(), "--property", "webinsight.report.rundata=true"};
        assertEquals(0, run(with(k6Run, "--out", tmp.resolve("k6").toString())), err());
        assertEquals(1, err().lines().count(), err());
        assertTrue(err().contains("webinsight.report.rundata does nothing on build-report") && err().contains("--write-run-data"),
                err());
        errBytes.reset();
        assertEquals(0, run(with(k6Run, "--write-run-data", "--out", tmp.resolve("k6-kept").toString())), err());
        assertEquals("", err(), "the option is there, the file is written");
    }

    private static String[] with(String[] first, String... more) {
        List<String> all = new java.util.ArrayList<>(java.util.Arrays.asList(first));
        all.addAll(java.util.Arrays.asList(more));
        return all.toArray(new String[0]);
    }

    /**
     * F-837: with a rate window or a scrape interval set, the first report named an own ${rateWindow} query with [1m]
     * in all four places, and the file filled in exactly as told was not judged under the same setting. Each name is
     * read off the JSON, filled in, and the report rebuilt with the same setting: 5 over a limit of 1 is a FAIL.
     */
    @Test
    void theFirstReportNamesTheRowsAsTheRebuildLooksForThem() throws Exception {
        File runData = jmeterRunData("plain");
        File rules = Files.writeString(tmp.resolve("rate-rules.json"), "{\"serverMetrics\": {\"components\": {\"shop\":"
                + " {\"type\": \"custom\"}, \"db\": {\"type\": \"postgres\"}}, \"asserts\": [{\"id\": \"errors\", \"component\":"
                + " \"shop\", \"query\": \"sum(rate(http_errors_total[${rateWindow}]))\", \"reduce\": {\"kind\": \"max\"},"
                + " \"fail\": {\"gt\": 1}}, {\"id\": \"commits\", \"component\": \"db\", \"metric\": \"throughput.commits\","
                + " \"fail\": {\"gt\": 1}}]}}").toFile();
        String prefix = "webinsight.report.servermetrics.";
        String[][] cases = {{"1m"}, {"4m", "ratewindow=4m"}, {"4m", "scrapeinterval=60s"}, {"2m", "scrapeinterval=30s"},
                {"60s", "ratewindow=60s"}, {"2m", "ratewindow=2m", "scrapeinterval=60s"},
                {"1m", "ratewindow=1m", "scrapeinterval=15s", "step=60s"}};
        for (String[] c : cases) {
            List<String> args = new ArrayList<>(List.of("--run-data", runData.getPath(), "--annotations", rules.getPath()));
            for (int i = 1; i < c.length; i++) {
                args.add("--property");
                args.add(prefix + c[i]);
            }
            String what = String.join(" ", c);
            String name = "sum(rate(http_errors_total[" + c[0] + "]))";
            File first = tmp.resolve("first-" + what.replaceAll("\\W", "-")).toFile();
            outBytes.reset();
            errBytes.reset();
            assertEquals(0, run(with(args.toArray(new String[0]), "--out", first.getPath())), err());
            assertTrue(outBytes.toString(StandardCharsets.UTF_8).contains("component/metric names: shop/" + name + ", db/throughput.commits. "), what + ": " + outBytes.toString(StandardCharsets.UTF_8));
            JsonNode series = json(first).get("serverData").get("series");
            assertEquals(name, series.get(0).get("metric").asText(), what);
            assertEquals("throughput.commits", series.get(1).get("metric").asText(), what);
            String page = Files.readString(first.toPath().resolve("web-insight-report.html"));
            assertEquals(!"1m".equals(c[0]), page.contains("\\\"serverRateWindow\\\":\\\"" + c[0] + "\\\""), what + ": the page's window");

            StringBuilder csv = new StringBuilder("time,component,metric,instance,value\n");
            long start = json(first).get("window").get("startMillis").asLong();
            for (int i = 0; i < 9; i++) {
                for (JsonNode s : series) {
                    csv.append(start + i * 5000L).append(',').append(s.get("component").asText()).append(',')
                            .append(s.get("metric").asText()).append(",,5\n");
                }
            }
            File filled = Files.writeString(tmp.resolve("filled.csv"), csv).toFile();
            File rebuilt = new File(first, "rebuilt");
            assertEquals(0, run(with(args.toArray(new String[0]), "--out", rebuilt.getPath(), "--servermetrics",
                    filled.getPath())), err());
            for (JsonNode judged : json(rebuilt).get("serverAsserts")) {
                assertEquals("FAIL", judged.get("status").asText(), what + ": " + judged);
            }
        }
    }

    /**
     * F-832, what Tutorial 16 says under CloudWatch and Datadog: both stamp a row with the beginning of its minute, and
     * the rows judged are those whose time lies in the run. For a run from 14:00:30 to 14:05:30 an event at 14:00:50 is
     * in the row of 14:00 and is not seen, and one at 14:05:50, after the run, is in the row of 14:05 and counts.
     */
    @Test
    void theRowsJudgedAtTheRunsTwoEndsAreTheTutorials() throws Exception {
        long first = 1_790_949_600_000L;   // 2026-10-02T14:00:00Z
        File jtl = Files.writeString(tmp.resolve("minutes.jtl"), "timeStamp,elapsed,label,responseCode,responseMessage,"
                + "threadName,success,bytes,sentBytes,grpThreads,allThreads,Latency,IdleTime,Connect\n"
                + (first + 30_000) + ",100,GET /a,200,OK,Users 1-1,true,1,1,1,1,1,0,1\n"
                + (first + 329_900) + ",100,GET /a,200,OK,Users 1-1,true,1,1,1,1,1,0,1\n").toFile();
        File runData = jmeterRunData(jtl, "minutes");
        String[][] tools = {
            {"cloudwatch", "aws-ec2", "status.check.failed", "AWS/EC2:StatusCheckFailed", "1"},
            {"datadog", "postgres", "deadlocks", "postgresql.deadlocks", "0.016666666666666666"}};
        for (String[] t : tools) {
            File rules = Files.writeString(tmp.resolve("ends.json"), "{\"serverMetrics\": {\"components\": {\"web\": {\"type\": \""
                    + t[1] + "\"}}, \"asserts\": [{\"component\": \"web\", \"metric\": \"" + t[2] + "\", \"fail\": {\"gt\": 0}}]}}").toFile();
            for (int row = 0; row <= 5; row++) {
                StringBuilder csv = new StringBuilder("time,component,metric,instance,value\n");
                for (int i = 0; i <= 5; i++) {
                    csv.append(first + i * 60_000L).append(",web,").append(t[3]).append(",one,").append(i == row ? t[4] : "0").append('\n');
                }
                File out = tmp.resolve(t[0] + row).toFile();
                assertEquals(0, run("--run-data", runData.getPath(), "--annotations", rules.getPath(), "--out", out.getPath(),
                        "--servermetrics", Files.writeString(tmp.resolve("rows.csv"), csv).toString(),
                        "--property", "webinsight.report.servermetrics.from=" + t[0],
                        "--property", "webinsight.report.servermetrics.step=60s"), err());
                JsonNode judged = json(out).get("serverAsserts").get(0);
                assertEquals(row == 0 ? "PASS" : "FAIL", judged.get("status").asText(), t[0] + ", the row of 14:0" + row + ": " + judged);
                assertEquals(5, judged.get("pointsJudged").asInt(), judged.toString());
            }
        }
    }

    /**
     * C-0787, found again under F-180: the check of the settings printed its line twice here, and the second line of
     * its one CONFIG ERROR began with "WARNING".
     */
    @Test
    void everyMistakeInTheSettingsIsSaidOnce() throws Exception {
        String[][] given = {
            {"webinsight.report.titel=x", "WARNING", "webinsight.report.titel", "0"},
            {"webinsight.report.server.minimumpoints=many", "WARNING", "minimumpoints", "0"},
            {"webinsight.report.baseline=C:\tests\base.jtl", "WARNING", "holds a control character", "0"},
            {"webinsight=.report.title=x", "CONFIG ERROR", "a property named", "1"},
        };
        String runData = jmeterRunData("plain").getPath();
        for (String[] g : given) {
            errBytes.reset();
            assertEquals(Integer.parseInt(g[3]), run("--run-data", runData, "--out",
                    tmp.resolve("mistake").toString(), "--property", g[0]), err());
            List<String> lines = err().lines().filter(l -> l.contains(g[2])).collect(Collectors.toList());
            assertEquals(1, lines.size(), g[0] + " in:\n" + err());
            assertTrue(lines.get(0).startsWith("WEB-INSIGHT-REPORT: " + g[1] + " - "), lines.get(0));
        }
    }

    @Test
    void itBuildsTheReportFromRunDataWithNoJMeterProperties() throws Exception {
        File out = tmp.resolve("report").toFile();
        int code = run("--run-data", jmeterRunData("plain").getPath(), "--out", out.getPath(),
                "--property", "webinsight.report.junit=true");
        assertEquals(0, code, err());
        assertTrue(new File(out, "web-insight-report.html").isFile());
        assertTrue(new File(out, "web-insight-report.xml").isFile(), "junit=true writes JUnit");
        JsonNode j = json(out);
        assertEquals("plain", j.path("testName").asText());
        assertFalse(j.has("tool"), "a JMeter run's JSON is as it was: no tool field (decision 12)");
        // The run's identity is its JTL's (FR-013)
        assertEquals(RunIdentity.of(new JtlParser().parse(PLAIN, "plain")), j.path("runId").asText());
    }

    @Test
    void serverAssertsGivenAsTheirOwnFileJudgeAsTheOneFileDoes() throws Exception {
        // Spec 005: --serverasserts beside --annotations, over the goldens' CSV collected in-process - the
        // collection reads the server file, and the run is judged as G4's one file judges it.
        File g4 = new File("../test-plans/goldens/gate-server.json");
        File csv = new File("../test-plans/goldens/server-metrics.csv");
        ObjectMapper mapper = new ObjectMapper();
        com.fasterxml.jackson.databind.node.ObjectNode client =
                (com.fasterxml.jackson.databind.node.ObjectNode) mapper.readTree(g4);
        com.fasterxml.jackson.databind.node.ObjectNode server = mapper.createObjectNode();
        server.set("serverMetrics", client.remove("serverMetrics"));
        File clientFile = tmp.resolve("client.json").toFile();
        File serverFile = tmp.resolve("server.json").toFile();
        mapper.writeValue(clientFile, client);
        mapper.writeValue(serverFile, server);
        File runData = jmeterRunData("plain");

        File one = tmp.resolve("one").toFile();
        assertEquals(0, run("--run-data", runData.getPath(), "--out", one.getPath(), "--annotations", g4.getPath(),
                "--servermetrics", csv.getPath(), "--property", "webinsight.report.servermetrics.step=1s"), err());
        File two = tmp.resolve("two").toFile();
        assertEquals(0, run("--run-data", runData.getPath(), "--out", two.getPath(), "--annotations",
                clientFile.getPath(), "--serverasserts", serverFile.getPath(), "--servermetrics", csv.getPath(),
                "--property", "webinsight.report.servermetrics.step=1s"), err());

        JsonNode a = json(one);
        JsonNode b = json(two);
        assertEquals("FAIL", b.path("serverStatus").asText(), "the server side was judged: " + b);
        for (String key : new String[]{"status", "gate", "assertions", "serverStatus", "serverComponents",
                "serverAsserts", "findings"}) {
            assertEquals(a.get(key), b.get(key), key);
        }
    }

    @Test
    void aNonJMeterRunNamesItsToolInTheJson() throws Exception {
        File out = tmp.resolve("k6").toFile();
        assertEquals(0, run("--run-data", k6RunData().getPath(), "--out", out.getPath()), err());
        JsonNode j = json(out);
        assertEquals("k6", j.path("tool").path("name").asText());
        assertEquals("2.4.0", j.path("tool").path("version").asText());
        assertEquals("checkout - DEV #7 (k6)", j.path("testName").asText());
    }

    @Test
    void aPropertyOnTheCommandLineWinsOverThePropertiesFile() throws Exception {
        Path props = tmp.resolve("run.properties");
        Files.writeString(props, "webinsight.report.junit=true\nwebinsight.report.filename=from-file.html\n");
        File out = tmp.resolve("p").toFile();
        assertEquals(0, run("--run-data", k6RunData().getPath(), "--out", out.getPath(), "--properties",
                props.toString(), "--property", "webinsight.report.filename=from-option.html"), err());
        assertTrue(new File(out, "from-option.html").isFile());
        assertTrue(new File(out, "from-option.xml").isFile(), "the file's junit=true still applies");
        assertFalse(new File(out, "from-file.html").exists());
    }

    /**
     * F-839: a rule that must fail the build stood in a file PowerShell wrote with {@code >}, and the command ended
     * with 0 and "nothing was declared". The same for the one setting a byte order mark takes.
     */
    @Test
    void settingsLostToThePropertiesFilesEncodingAreAConfigError() throws Exception {
        Path rules = Files.writeString(tmp.resolve("rules.json"), "{\"assertions\":[{\"id\":\"slow\",\"target\":"
                + "{\"scope\":\"overall\"},\"metric\":\"mean\",\"fail\":{\"gt\":0}}]}");
        String settings = "webinsight.report.annotations=" + rules.toString().replace('\\', '/')
                + "\r\nwebinsight.report.failonassert=true\r\n";
        Path good = Files.writeString(tmp.resolve("good.properties"), settings);
        Path utf16 = Files.write(tmp.resolve("utf16.properties"), ("\uFEFF" + settings).getBytes(StandardCharsets.UTF_16LE));
        Path marked = Files.write(tmp.resolve("marked.properties"), ("\uFEFF" + settings).getBytes(StandardCharsets.UTF_8));
        String runData = jmeterRunData("plain").getPath();

        assertEquals(1, run("--run-data", runData, "--out", tmp.resolve("a").toString(), "--properties", good.toString()));
        assertTrue(err().contains("WEB-INSIGHT-REPORT: ASSERT FAIL"), err());
        for (Path lost : List.of(utf16, marked)) {
            errBytes.reset();
            assertEquals(1, run("--run-data", runData, "--out", tmp.resolve("b" + lost.getFileName()).toString(),
                    "--properties", lost.toString()), err());
            List<String> said = err().lines().filter(l -> l.startsWith("WEB-INSIGHT-REPORT: CONFIG ERROR - "))
                    .collect(Collectors.toList());
            assertEquals(1, said.size(), err());
            assertTrue(said.get(0).contains("never reached the plugin: webinsight.report.annotations"), err());
            assertEquals(lost == utf16, said.get(0).contains("webinsight.report.failonassert"), err());
            // The opt-out buys back the exit code, and only that. In a broken file it would be lost as well
            errBytes.reset();
            assertEquals(0, run("--run-data", runData, "--out", tmp.resolve("c" + lost.getFileName()).toString(),
                    "--properties", lost.toString(), "--property", "webinsight.report.failonerror=false"), err());
            assertTrue(err().contains("WEB-INSIGHT-REPORT: CONFIG ERROR - "), err());
        }
    }

    /**
     * The message and Tutorial 14 say to write a letter that is not plain English by its number, because no way of saving
     * the file is right in both commands: build-report reads UTF-8, JMeter a byte a character.
     */
    @Test
    void aLetterWrittenByItsNumberIsRightHoweverTheFileIsSaved() throws Exception {
        String runData = jmeterRunData("\u00DCbersicht \u20AC \u4E2D").getPath();
        String byNumber = "webinsight.report.title=\\u00DCbersicht \\u20AC \\u4E2D\r\n";
        String asItIs = "webinsight.report.title=\u00DCbersicht \u20AC \u4E2D\r\n";
        int i = 0;
        for (Object[] c : new Object[][] {{byNumber, StandardCharsets.US_ASCII, 0}, {asItIs, StandardCharsets.UTF_8, 0},
                {asItIs, StandardCharsets.US_ASCII, 1}, {asItIs, java.nio.charset.Charset.forName("windows-1252"), 1}}) {
            String file = Files.write(tmp.resolve(i + ".properties"), ((String) c[0]).getBytes((java.nio.charset.Charset) c[1])).toString();
            errBytes.reset();
            assertEquals(c[2], run("--run-data", runData, "--out", tmp.resolve("o" + i++).toString(), "--properties", file), c[1] + err());
            assertEquals((int) c[2] == 1, err().contains("is not this run's test name"), err());
        }
    }

    /**
     * The review of F-839. Two files whose lost setting stands in a value ended with 0 and no word: one that PowerShell's
     * {@code >>} added to after a line with no line end, and one with an indented line. And a lost copy of a setting the
     * run was given with {@code --property} ended with 1, though nothing was missing.
     */
    @Test
    void whatEndsTheRunIsASettingLostAndNotALostCopyOfOne() throws Exception {
        byte[] added = "webinsight.report.failonassert=true\r\n".getBytes(StandardCharsets.UTF_16LE);
        byte[] good = "webinsight.report.filename=checkout.html".getBytes(StandardCharsets.US_ASCII);
        byte[] both = java.util.Arrays.copyOf(good, good.length + added.length);
        System.arraycopy(added, 0, both, good.length, added.length);
        byte[] indented = "\uFEFF  webinsight.report.failonassert = true\r\n".getBytes(StandardCharsets.UTF_16LE);
        String runData = jmeterRunData("plain").getPath();
        String lost = "WEB-INSIGHT-REPORT: CONFIG ERROR - 1 setting never reached the plugin: webinsight.report.failonassert.";
        // Below another line nothing of an indented setting is left in what Java reads, so the file is read again
        byte[] below = "\uFEFFsummariser.name=nightly\r\n  webinsight.report.failonassert=true\r\n".getBytes(StandardCharsets.UTF_16LE);
        for (byte[] bytes : new byte[][] {both, indented, below}) {
            String file = Files.write(tmp.resolve("lost.properties"), bytes).toString();
            errBytes.reset();
            assertEquals(1, run("--run-data", runData, "--out", tmp.resolve("lost").toString(), "--properties", file), err());
            assertTrue(err().contains(lost), err());
        }
        assertFalse(err().contains("has a wrong value"), err());
        String other = Files.write(tmp.resolve("other.properties"),
                "\uFEFFsummariser.name=nightly\r\n  summariser.interval=30\r\n".getBytes(StandardCharsets.UTF_16LE)).toString();
        errBytes.reset();
        assertEquals(0, run("--run-data", runData, "--out", tmp.resolve("none").toString(), "--properties", other), err());
        assertFalse(err().contains("CONFIG ERROR"), "no setting of this report in it: " + err());
        assertTrue(err().contains("WEB-INSIGHT-REPORT: WARNING - a properties file of this run holds text saved as UTF-16"), err());
        String copy = Files.write(tmp.resolve("copy.properties"), indented).toString();
        errBytes.reset();
        assertEquals(0, run("--run-data", runData, "--out", tmp.resolve("copy").toString(), "--properties", copy,
                "--property", "webinsight.report.failonassert=true"), err());
        assertFalse(err().contains("CONFIG ERROR"), err());
        assertTrue(err().contains("WEB-INSIGHT-REPORT: WARNING - webinsight.report.failonassert has the same value in the run"), err());
        // --property wins over every file, so another value there is an answer, not a doubt
        errBytes.reset();
        assertEquals(0, run("--run-data", runData, "--out", tmp.resolve("other").toString(), "--properties", copy,
                "--property", "webinsight.report.failonassert=false"), err());
        assertTrue(err().contains("WEB-INSIGHT-REPORT: WARNING - webinsight.report.failonassert: the value of the command line counts."),
                err());
        // The gate switched on behind an older "false": the run used the "false" and ended with 0
        byte[] off = "webinsight.report.failonassert=false\r\n".getBytes(StandardCharsets.US_ASCII);
        byte[] twice = java.util.Arrays.copyOf(off, off.length + added.length);
        System.arraycopy(added, 0, twice, off.length, added.length);
        errBytes.reset();
        assertEquals(1, run("--run-data", runData, "--out", tmp.resolve("twice").toString(), "--properties",
                Files.write(tmp.resolve("twice.properties"), twice).toString()), err());
        assertTrue(err().contains("WEB-INSIGHT-REPORT: CONFIG ERROR - webinsight.report.failonassert stands twice with different"
                + " values, and nobody can tell which one was meant: the run uses \"false\"."), err());
    }

    @Test
    void aTitleThatIsNotTheRunsTestNameIsRefused() throws Exception {
        // It would give the report another run's identity (A1)
        int code = run("--run-data", k6RunData().getPath(), "--out", tmp.resolve("t").toString(),
                "--property", "webinsight.report.title=Another run");
        assertEquals(1, code);
        assertTrue(err().contains("is not this run's test name"), err());
    }

    @Test
    void aBaselineOnAnotherToolsRunIsCompared() throws Exception {
        // Spec 004 lifts spec 001's decision 6 (FR-017): a k6 run against a JMeter results file is compared,
        // without judging (two tools), where it used to be left out with a sentence
        File out = tmp.resolve("b").toFile();
        assertEquals(0, run("--run-data", k6RunData().getPath(), "--out", out.getPath(), "--baseline",
                PLAIN.getPath()), err());
        assertFalse(err().contains("is left out"), err());
        String html = Files.readString(new File(out, "web-insight-report.html").toPath(), StandardCharsets.UTF_8);
        assertTrue(compared(html), "the k6 run is compared with the JMeter baseline");
        assertTrue(html.replace("\\\"", "\"").contains("\"sameTool\":false"), "as a pair of two tools");

        // and on a JMeter run the same baseline is compared, as on jmeter -g, as one tool
        File jmeter = tmp.resolve("j").toFile();
        assertEquals(0, run("--run-data", jmeterRunData("plain").getPath(), "--out", jmeter.getPath(), "--baseline",
                PLAIN.getPath()), err());
        String compared = Files.readString(new File(jmeter, "web-insight-report.html").toPath(),
                StandardCharsets.UTF_8);
        assertTrue(compared(compared), "a JMeter run's baseline is compared");
        assertTrue(compared.replace("\\\"", "\"").contains("\"sameTool\":true"), "as a pair of one tool");
    }

    @Test
    void aBaselineThatIsRunDataIsCompared() throws Exception {
        // Spec 004, User Story 3: a baseline is a JMeter results file or run data, read by its content
        File runData = jmeterRunData("plain");
        File out = tmp.resolve("rd").toFile();
        assertEquals(0, run("--run-data", runData.getPath(), "--out", out.getPath(), "--baseline", runData.getPath()),
                err());
        String html = Files.readString(new File(out, "web-insight-report.html").toPath(), StandardCharsets.UTF_8);
        assertTrue(compared(html), "a baseline of run data is compared");
    }

    /** Whether the page's payload carries a comparison: report.js names the key on every page, the payload only when built. */
    private static boolean compared(String html) {
        return html.replace("\\\"", "\"").contains("\"hasComparison\":true");
    }

    @Test
    void fromK6ItReadsK6sOwnFilesAndKeepsTheRunDataWhenAsked() throws Exception {
        // Decision 8: the report's k6 adapter
        File k1 = new File("../test-plans/run-data/K1");
        File out = tmp.resolve("k6-files").toFile();
        assertEquals(0, run("--from", "k6", "--k6-results", new File(k1, "results.csv.gz").getPath(),
                "--k6-summary", new File(k1, "summary.json").getPath(), "--out", out.getPath(), "--write-run-data",
                "--property", "webinsight.report.title=K1 (k6)"), err());
        JsonNode j = json(out);
        assertEquals("k6", j.path("tool").path("name").asText());
        assertEquals("K1 (k6)", j.path("testName").asText(), "the title is the run's test name");
        assertTrue(new File(out, "web-insight-report-run-data.jsonl.gz").isFile(), "--write-run-data keeps it");
        assertTrue(outBytes.toString(StandardCharsets.UTF_8).contains("132 requests"),
                outBytes.toString(StandardCharsets.UTF_8));
    }

    @Test
    void fromTakesK6Only() {
        assertEquals(1, run("--from", "gatling", "--k6-results", "x.csv", "--out", tmp.toString()));
        assertTrue(err().contains("--from takes k6"), err());
        errBytes.reset();
        assertEquals(1, run("--from", "k6", "--k6-results", "x.csv", "--run-data", "y.jsonl", "--out", tmp.toString()));
        assertTrue(err().contains("give the run once"), err());
    }

    @Test
    void usageFaultsExit1WithTheUsage() {
        assertEquals(1, run("--out", tmp.toString()));
        assertTrue(err().contains("is required") && err().contains("usage: build-report"), err());
        assertEquals(1, run("--run-data", "missing.jsonl", "--out", tmp.toString()));
        assertTrue(err().contains("does not exist"), err());
    }

    /** F-869: as wir-collect says it, the place of a word that no option takes, and never the word. */
    @Test
    void aWordWhereNoneBelongsIsNeverRepeated() {
        String[][] typed = {
                {"after --out", "--out", "my", "stray-word"},
                {"after --write-run-data", "--write-run-data", "stray-word"},
                {"after --property", "--property", "webinsight.report.title=My", "stray-word"},
                {"at the start", "stray-word"},
        };
        for (String[] line : typed) {
            errBytes.reset();
            assertEquals(1, run(java.util.Arrays.copyOfRange(line, 1, line.length)));
            assertTrue(err().startsWith("build-report: unexpected argument " + line[0]
                    + ": an option starts with --, and a value with a blank in it goes in quotes"), err());
            assertFalse(err().contains("stray-word"), err());
        }
    }

    /** F-869: nor the value that stands in one word with an option, or behind --property without an equals sign. */
    @Test
    void anOptionIsNamedWithoutTheValueInItsWord() {
        String[][] typed = {
                {"unknown option --out=...", "--out=stray-word", "x"},
                {"--token=... needs a value", "--token=stray-word"},
                {"--property takes key=value", "--property", "stray-word"},
                {"--property takes key=value", "--property", "=stray-word"},
        };
        for (String[] line : typed) {
            errBytes.reset();
            assertEquals(1, run(java.util.Arrays.copyOfRange(line, 1, line.length)));
            assertFalse(err().contains("stray-word"), err());
            assertTrue(err().startsWith("build-report: " + line[0]), err());
        }
    }

    @Test
    void helpListsEveryOption() {
        assertEquals(0, run("--help"));
        String help = outBytes.toString(StandardCharsets.UTF_8);
        for (String option : new String[]{"--run-data", "--out", "--annotations", "--serverasserts", "--servermetrics",
                "--baseline",
                "--property", "--properties"}) {
            assertTrue(help.contains(option), option);
        }
        // With --run-data the option is refused, so the advice says which files it goes with
        assertTrue(help.replaceAll("\\s+", " ").contains("webinsight.report.rundata (with --from k6 use --write-run-data)"), help);
    }
}
