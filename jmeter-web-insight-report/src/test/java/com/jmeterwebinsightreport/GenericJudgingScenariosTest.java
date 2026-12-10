package com.jmeterwebinsightreport;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Spec 007's seventeen scenarios (spec.md, "The scenarios (the contract)"), through the real collector and judge:
 * {@code build-report} reads a made-up run, its client and server asserts and a CSV of server data, as the workbook
 * experiment {@code run-experiment.mjs} does, and the report's JSON is held to the "After" column.
 *
 * <p>The run is "Orders API": one GET a second and one POST every 5 seconds, with two client asserts that PASS in
 * every scenario. Its server data repeats three values, so a tester expects PASS (CPU peak 62%), PASS (CPU average
 * about 48%), WARN (memory peak 78%) and FAIL (database connections peak 47) wherever there are three points or more.
 */
class GenericJudgingScenariosTest {

    private static final long T0 = Instant.parse("2026-12-09T08:00:00Z").toEpochMilli();
    private static final double[] CPU = {35, 62, 48};
    private static final double[] MEMORY = {71, 78, 77};
    private static final double[] CONNECTIONS = {22, 47, 31};
    private static final List<String> TESTER_EXPECTS = Arrays.asList("PASS", "PASS", "WARN", "FAIL");
    private static final ObjectMapper JSON = new ObjectMapper();

    @TempDir
    static Path dir;

    private static final Map<Integer, File> RUNS = new HashMap<>();

    // ---- the contract ------------------------------------------------------------------------------

    @Test
    void s01OneHourThreePointsTwentyMinutesApartIsJudgedOnThem() throws Exception {
        JsonNode r = scenario("01", 60, new long[] {600, 1800, 3000}, null);
        assertJudgedAsATesterExpects(r, 3, 1.0);
        assertEquals(Arrays.asList(62.0, 48.3333, 78.0, 47.0), actuals(r));
    }

    @Test
    void s02TheSameWithTheStepGivenAsTwentyMinutes() throws Exception {
        assertJudgedAsATesterExpects(scenario("02", 60, new long[] {600, 1800, 3000}, null,
                "webinsight.report.servermetrics.step=20m"), 3, 1.0);
    }

    @Test
    void s03TheSameWithTheFloorAtZero() throws Exception {
        assertJudgedAsATesterExpects(scenario("03", 60, new long[] {600, 1800, 3000}, 0.0), 3, 1.0);
    }

    @Test
    void s04TheSameWithTheStepGivenAndTheFloorAtZero() throws Exception {
        assertJudgedAsATesterExpects(scenario("04", 60, new long[] {600, 1800, 3000}, 0.0,
                "webinsight.report.servermetrics.step=20m"), 3, 1.0);
    }

    @Test
    void s05OneHourAPointEveryFiveMinutes() throws Exception {
        assertJudgedAsATesterExpects(scenario("05", 60, every(10, 300, 3600), null), 12, 1.0);
    }

    @Test
    void s06ThirtyMinutesAPointEveryFiveMinutes() throws Exception {
        assertJudgedAsATesterExpects(scenario("06", 30, every(10, 300, 1800), null), 6, 1.0);
    }

    @Test
    void s07TenMinutesAPointEveryMinute() throws Exception {
        assertJudgedAsATesterExpects(scenario("07", 10, every(5, 60, 600), null), 10, 1.0);
    }

    @Test
    void s08FiveMinutesAPointEveryMinute() throws Exception {
        assertJudgedAsATesterExpects(scenario("08", 5, every(5, 60, 300), null), 5, 1.0);
    }

    @Test
    void s09TheSameWithTheStepGivenAsOneMinute() throws Exception {
        assertJudgedAsATesterExpects(scenario("09", 5, every(5, 60, 300), null,
                "webinsight.report.servermetrics.step=1m"), 5, 1.0);
    }

    @Test
    void s10TwoMinutesAPointEverySecond() throws Exception {
        assertJudgedAsATesterExpects(scenario("10", 2, every(0, 1, 120), null), 121, 1.0);
    }

    @Test
    void s11AMinimumOfFivePointsLeavesThreeNotJudgedWithTheirNumbers() throws Exception {
        JsonNode r = scenario("11", 60, new long[] {600, 1800, 3000}, 0.0,
                "webinsight.report.servermetrics.step=20m", "webinsight.report.server.minimumpoints=5");
        assertNotJudged(r, "TOO_FEW_POINTS", 3);
        assertEquals(Arrays.asList(62.0, 48.3333, 78.0, 47.0), actuals(r));
    }

    @Test
    void s12AHoleOfThreeMissingPointsIsJudgedOnTheNineThereAre() throws Exception {
        JsonNode r = scenario("12", 60, withoutMinutes(every(10, 300, 3600), 25, 30, 35), null);
        assertJudgedAsATesterExpects(r, 9, 0.75);
        // What each verdict stands on (FR-008), in the JSON after criteria and in JUnit in the owner's words.
        for (JsonNode a : r.get("serverAsserts")) {
            assertEquals("2026-12-09T08:00:10Z", a.get("firstPointTime").asText(), a.toString());
            assertEquals("2026-12-09T08:55:10Z", a.get("lastPointTime").asText(), a.toString());
            assertEquals(300.0, a.get("pointSpacingSeconds").asDouble(), 0.0, a.toString());
            assertEquals("2026-12-09T08:20:10Z", a.get("dataGap").get("from").asText(), a.toString());
            assertEquals("2026-12-09T08:40:10Z", a.get("dataGap").get("to").asText(), a.toString());
        }
        String junit = junitOf("12");
        assertTrue(junit.contains("points:    on 9 points · one point every 5 min · coverage 75% (9 of 12)\n"
                + "gap:       no point between 2026-12-09T08:20:10Z and 2026-12-09T08:40:10Z (1200 s)\n"), junit);
    }

    @Test
    void s13TheSameUnderAFloorOfNinetyIsLowCoverageWithTheHoleAndTheNumbers() throws Exception {
        JsonNode r = scenario("13", 60, withoutMinutes(every(10, 300, 3600), 25, 30, 35), 0.9);
        assertNotJudged(r, "LOW_COVERAGE", 9);
        assertEquals(0.75, r.get("serverAsserts").get(0).get("coverage").asDouble(), 0.0);
        assertEquals(Arrays.asList(62.0, 48.3333, 78.0, 47.0), actuals(r));
        String reason = r.get("serverAsserts").get(0).get("reason").asText();
        assertTrue(reason.contains("75% (9 of 12)") && reason.contains("90%")
                && reason.contains("no point between 2026-12-09T08:20:10Z and 2026-12-09T08:40:10Z"), reason);
        // A not-judged row says its number beside its problem in JUnit too (FR-006), under a <skipped> (A30).
        String junit = junitOf("13");
        assertTrue(junit.matches("(?s).*<skipped message=\"[^\"]*\">\n[^<]*\nproblem:   [^\n]*\nactual:    62 %\n"
                + "points:    on 9 points · one point every 5 min · coverage 75% \\(9 of 12\\)\n.*"), junit);
    }

    @Test
    void s14NoPointInTheFirstNinetySecondsAndTheRampUpLeftOutIsJudgedOnTheJudgedTime() throws Exception {
        // perf hub's run #1006: points every 15 s from 90 s on, a ramp-up of 2 minutes left out, a floor of 90%.
        JsonNode r = scenario("14", 10, every(90, 15, 600), 0.9, "webinsight.report.rampup=120000");
        assertJudgedAsATesterExpects(r, 33, 1.0);
    }

    @Test
    void s15OnePointIsJudgedOnItWithNoSpacingAndNoCoverage() throws Exception {
        JsonNode r = scenario("15", 60, new long[] {1800}, null);
        assertEquals(Arrays.asList("PASS", "PASS", "PASS", "PASS"), statuses(r));
        assertEquals(Arrays.asList(35.0, 35.0, 71.0, 22.0), actuals(r));
        assertPointsAndCoverage(r, 1, null);
        for (JsonNode a : r.get("serverAsserts")) {
            assertEquals("2026-12-09T08:30:00Z", a.get("firstPointTime").asText(), a.toString());
            assertEquals("2026-12-09T08:30:00Z", a.get("lastPointTime").asText(), a.toString());
            assertTrue(a.get("pointSpacingSeconds").isNull() && a.get("dataGap").isNull(), "nothing to space: " + a);
        }
        // Every assert PASSes, and a PASS is a bare JUnit testcase: the figures are the JSON's here.
    }

    @Test
    void s16TwoPointsAreJudgedOnThemWithNoSpacingAndNoCoverage() throws Exception {
        JsonNode r = scenario("16", 60, new long[] {600, 3000}, null);
        assertEquals(TESTER_EXPECTS, statuses(r));
        assertPointsAndCoverage(r, 2, null);
    }

    @Test
    void s17OnePointUnderAFloorIsLowCoverageSayingTheSpacingCouldNotBeRead() throws Exception {
        JsonNode r = scenario("17", 60, new long[] {1800}, 0.9);
        assertNotJudged(r, "LOW_COVERAGE", 1);
        assertEquals(Arrays.asList(35.0, 35.0, 71.0, 22.0), actuals(r));
        assertTrue(r.get("serverAsserts").get(0).get("coverage").isNull(), r.toString());
        String reason = r.get("serverAsserts").get(0).get("reason").asText();
        assertTrue(reason.contains("could not be read") && reason.contains("--step"), reason);
        assertTrue(junitOf("17").contains("\nactual:    35 %\npoints:    on 1 point · spacing not known, so coverage is"
                + " not counted\ninstances: 1"), junitOf("17"));
    }

    // ---- what is held ------------------------------------------------------------------------------

    /** PASS, PASS, WARN, FAIL on {@code points} points at {@code coverage}; the client side PASSes 2 of 2. */
    private static void assertJudgedAsATesterExpects(JsonNode r, int points, double coverage) {
        assertEquals(TESTER_EXPECTS, statuses(r), r.get("serverAsserts").toString());
        assertPointsAndCoverage(r, points, coverage);
    }

    private static void assertNotJudged(JsonNode r, String reason, int points) {
        for (JsonNode a : r.get("serverAsserts")) {
            assertEquals("NOT_JUDGED", a.get("status").asText(), a.toString());
            assertEquals(reason, a.get("notJudged").asText(), a.toString());
            assertEquals(points, a.get("pointsJudged").asInt(), a.toString());
        }
    }

    private static void assertPointsAndCoverage(JsonNode r, int points, Double coverage) {
        for (JsonNode a : r.get("serverAsserts")) {
            assertEquals(points, a.get("pointsJudged").asInt(), a.toString());
            if (coverage == null) {
                assertTrue(a.get("coverage").isNull(), "no spacing, no coverage: " + a);
            } else {
                assertEquals(coverage, a.get("coverage").asDouble(), 0.0, a.toString());
            }
        }
    }

    /** The JUnit file scenario {@code id} wrote, with its XML escapes read back. */
    private static String junitOf(String id) throws IOException {
        return new String(Files.readAllBytes(dir.resolve("out-" + id).resolve("web-insight-report.xml")),
                StandardCharsets.UTF_8).replace("&gt;", ">").replace("&lt;", "<").replace("&apos;", "'");
    }

    private static List<String> statuses(JsonNode r) {
        List<String> out = new ArrayList<>();
        for (JsonNode a : r.get("serverAsserts")) {
            out.add(a.get("status").asText());
        }
        return out;
    }

    private static List<Double> actuals(JsonNode r) {
        List<Double> out = new ArrayList<>();
        for (JsonNode a : r.get("serverAsserts")) {
            out.add(a.get("actual").isNull() ? null : a.get("actual").asDouble());
        }
        return out;
    }

    // ---- the inputs, as run-experiment.mjs writes them -------------------------------------------------

    private static JsonNode scenario(String id, int minutes, long[] offsetsSeconds, Double floor, String... properties)
            throws IOException {
        Path in = Files.createDirectories(dir.resolve("in-" + id));
        File client = in.resolve("report-annotations.json").toFile();
        Files.write(client.toPath(), CLIENT_ASSERTS.getBytes(StandardCharsets.UTF_8));
        File server = in.resolve("server-asserts.json").toFile();
        Files.write(server.toPath(), serverAsserts(floor).getBytes(StandardCharsets.UTF_8));
        File csv = in.resolve("server-data.csv").toFile();
        Files.write(csv.toPath(), csv(offsetsSeconds).getBytes(StandardCharsets.UTF_8));
        Path out = dir.resolve("out-" + id);
        List<String> args = new ArrayList<>(Arrays.asList("--run-data", run(minutes).getPath(),
                "--annotations", client.getPath(), "--serverasserts", server.getPath(),
                "--servermetrics", csv.getPath(), "--out", out.toString(), "--property", "webinsight.report.junit=true"));
        for (String p : properties) {
            args.add("--property");
            args.add(p);
        }
        ByteArrayOutputStream console = new ByteArrayOutputStream();
        PrintStream stream = new PrintStream(console, true, StandardCharsets.UTF_8);
        int exit = BuildReport.run(args.toArray(new String[0]), stream, stream, Collections.<String, String>emptyMap());
        String said = console.toString(StandardCharsets.UTF_8);
        assertEquals(0, exit, said);
        JsonNode report = JSON.readTree(out.resolve("web-insight-report.json").toFile());
        assertEquals("PASS", report.get("status").asText(), "the client side PASSes in every scenario: " + said);
        return report;
    }

    /** One GET a second and one POST every 5 seconds, for {@code minutes}; the run ends at 09:00:00.350 for 60. */
    private static synchronized File run(int minutes) throws IOException {
        File cached = RUNS.get(minutes);
        if (cached != null) {
            return cached;
        }
        StringBuilder lines = new StringBuilder();
        lines.append("{\"type\":\"run\",\"formatVersion\":\"1.1\",\"tool\":{\"name\":\"jmeter\",\"version\":\"5.6.3\"},")
                .append("\"testName\":\"Orders API, a ").append(minutes).append("-minute run\",")
                .append("\"producer\":{\"name\":\"made-up-run-for-the-review\",\"version\":\"1\"}}\n");
        lines.append("{\"type\":\"users\",\"time\":").append(T0).append(",\"active\":5}\n");
        int seconds = minutes * 60;
        for (int s = 0; s <= seconds; s++) {
            sample(lines, "GET /api/orders", T0 + s * 1000L, 80 + (s * 37) % 80, "200", "OK", s);
            if (s % 5 == 0) {
                sample(lines, "POST /api/orders", T0 + s * 1000L + 200, 150 + (s * 53) % 200, "201", "Created", s);
            }
        }
        File f = dir.resolve("run-" + minutes + "-minutes.jsonl").toFile();
        Files.write(f.toPath(), lines.toString().getBytes(StandardCharsets.UTF_8));
        RUNS.put(minutes, f);
        return f;
    }

    private static void sample(StringBuilder lines, String name, long start, int elapsed, String code, String message,
                               int s) {
        lines.append("{\"type\":\"sample\",\"name\":\"").append(name).append("\",\"start\":").append(start)
                .append(",\"elapsed\":").append(elapsed).append(",\"success\":true,\"code\":\"").append(code)
                .append("\",\"message\":\"").append(message).append("\",\"user\":\"user ").append(1 + s % 5)
                .append("\",\"threads\":5}\n");
    }

    private static final String CLIENT_ASSERTS = "{\"version\":\"1.0\",\"assertions\":["
            + "{\"id\":\"get-orders-95th-percentile-under-500-ms\",\"target\":{\"sampler\":\"GET /api/orders\"},"
            + "\"metric\":\"p95\",\"warn\":{\"gt\":300},\"fail\":{\"gt\":500}},"
            + "{\"id\":\"whole-run-error-rate-under-1-percent\",\"target\":{\"scope\":\"overall\"},"
            + "\"metric\":\"errorRate\",\"fail\":{\"gt\":1}}]}";

    private static String serverAsserts(Double floor) {
        return "{\"serverMetrics\":{\"components\":{"
                + "\"orders-api\":{\"type\":\"custom\",\"description\":\"Orders API\"},"
                + "\"orders-database\":{\"type\":\"custom\",\"description\":\"Orders database\"}},"
                + "\"asserts\":["
                + "{\"id\":\"orders-api-cpu-peak\",\"component\":\"orders-api\",\"query\":\"cpu_percent\",\"unit\":\"%\","
                + "\"reduce\":{\"kind\":\"max\"},\"across\":\"max\",\"warn\":{\"gt\":70},\"fail\":{\"gt\":80}},"
                + "{\"id\":\"orders-api-cpu-average\",\"component\":\"orders-api\",\"query\":\"cpu_percent\",\"unit\":\"%\","
                + "\"reduce\":{\"kind\":\"avg\"},\"across\":\"max\",\"fail\":{\"gt\":60}},"
                + "{\"id\":\"orders-api-memory-peak\",\"component\":\"orders-api\",\"query\":\"memory_used_percent\","
                + "\"unit\":\"%\",\"reduce\":{\"kind\":\"max\"},\"across\":\"max\",\"warn\":{\"gt\":75},\"fail\":{\"gt\":90}},"
                + "{\"id\":\"orders-database-connections-peak\",\"component\":\"orders-database\","
                + "\"query\":\"connections_in_use\",\"unit\":\"\",\"reduce\":{\"kind\":\"max\"},\"across\":\"max\","
                + "\"warn\":{\"gt\":30},\"fail\":{\"gt\":40}}]"
                + (floor == null ? "" : ",\"collection\":{\"coverageFloor\":" + floor + "}") + "}}";
    }

    /** The three series at each offset, the values repeating by the offset's place in the list. */
    private static String csv(long[] offsetsSeconds) {
        StringBuilder rows = new StringBuilder("time,component,metric,instance,value\n");
        for (int i = 0; i < offsetsSeconds.length; i++) {
            String t = Instant.ofEpochMilli(T0 + offsetsSeconds[i] * 1000).toString();
            rows.append(t).append(",orders-api,cpu_percent,,").append(number(CPU[i % 3])).append('\n');
            rows.append(t).append(",orders-api,memory_used_percent,,").append(number(MEMORY[i % 3])).append('\n');
            rows.append(t).append(",orders-database,connections_in_use,,").append(number(CONNECTIONS[i % 3])).append('\n');
        }
        return rows.toString();
    }

    private static String number(double v) {
        return String.valueOf((long) v);
    }

    private static long[] every(long firstSecond, long stepSeconds, long runSeconds) {
        List<Long> out = new ArrayList<>();
        for (long s = firstSecond; s <= runSeconds; s += stepSeconds) {
            out.add(s);
        }
        return out.stream().mapToLong(Long::longValue).toArray();
    }

    /** {@code offsets} without the points of the given minutes (each offset's whole minute). */
    private static long[] withoutMinutes(long[] offsets, long... minutes) {
        List<Long> out = new ArrayList<>();
        outer:
        for (long o : offsets) {
            for (long m : minutes) {
                if (o / 60 == m) {
                    continue outer;
                }
            }
            out.add(o);
        }
        return out.stream().mapToLong(Long::longValue).toArray();
    }
}
