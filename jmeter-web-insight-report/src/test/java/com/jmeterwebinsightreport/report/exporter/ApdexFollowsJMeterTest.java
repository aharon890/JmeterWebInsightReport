package com.jmeterwebinsightreport.report.exporter;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jmeterwebinsightreport.core.model.OverallMetrics;
import com.jmeterwebinsightreport.core.model.ReportData;
import com.jmeterwebinsightreport.core.model.SamplerStatistics;
import com.jmeterwebinsightreport.core.stats.LiveStatisticsEngine;
import com.jmeterwebinsightreport.report.generator.NonZeroExit;
import com.jmeterwebinsightreport.report.generator.ReportArtifacts;
import com.jmeterwebinsightreport.report.generator.ReportConfiguration;
import com.jmeterwebinsightreport.report.generator.WebInsightReportGenerator;
import com.jmeterwebinsightreport.report.listener.WebInsightReportListener;
import org.apache.jmeter.samplers.SampleEvent;
import org.apache.jmeter.samplers.SampleResult;
import org.apache.jmeter.util.JMeterUtils;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The Apdex of a run is the one JMeter's HTML report gives for the same results file: its two thresholds, T and F, read
 * from JMeter's own properties, and every row of the file counted, on every way a report is made. The answers in
 * {@code test-plans/apdex-known-answers} are JMeter's, one {@code jmeter -g} a pair of thresholds; nothing here is
 * worked out by this plugin.
 */
class ApdexFollowsJMeterTest {

    private static final File KNOWN = new File("../test-plans/apdex-known-answers");
    private static final File RESULTS = new File(KNOWN, "results.jtl");
    /** A real run with transactions that generate a parent sample, one inside another, and requests with redirects. */
    private static final File NESTED = new File(KNOWN, "parent-sample-results.jtl");
    /** How deep each row of a round of {@link #NESTED} sits in its sample: JMeter writes a sample, then what ran in it. */
    private static final int[] DEPTHS = {0, 1, 1, 0, 0, 0, 0, 1, 1, 2, 3, 2, 1, 0};
    private static final String OVERRIDE = "webinsight.apdex.threshold";
    private static final String JMETER_T = "jmeter.reportgenerator.apdex_satisfied_threshold";
    private static final String JMETER_F = "jmeter.reportgenerator.apdex_tolerated_threshold";
    /** The JSON file writes a score with three decimals, as JMeter's report shows it. */
    private static final double THREE_DECIMALS = 0.0005 + 1e-9;
    /** The report data keeps the score itself, as JMeter's report data does: a rule is judged on it (F-117). */
    private static final double THE_SCORE_ITSELF = 1e-12;

    private static JsonNode answers;
    private static JsonNode nested;

    @TempDir
    Path work;

    private final Map<String, String> props = new HashMap<>();

    @BeforeAll
    static void loadTheAnswers() throws IOException {
        answers = new ObjectMapper().readTree(new File(KNOWN, "expected.json")).get("answers");
        nested = new ObjectMapper().readTree(new File(KNOWN, "parent-sample-expected.json"));
        if (JMeterUtils.getJMeterProperties() == null) {
            File empty = File.createTempFile("wir-test-", ".properties");
            empty.deleteOnExit();
            JMeterUtils.loadJMeterProperties(empty.getAbsolutePath());
        }
    }

    @BeforeEach
    void aRunOfItsOwn() {
        WebInsightReportGenerator.beginTestRun();
    }

    private static JsonNode answer(int t, int f) {
        return answer(answers, t, f);
    }

    private static JsonNode answer(JsonNode answers, int t, int f) {
        for (JsonNode a : answers) {
            if (a.get("satisfiedThreshold").asInt() == t && a.get("toleratedThreshold").asInt() == f) {
                return a;
            }
        }
        throw new AssertionError("no answer of JMeter's for " + t + " and " + f);
    }

    /** Every score of the report beside JMeter's, the run's and each sampler's. */
    private static void isJMeters(int t, int f, ReportData data, String when) {
        isJMeters(answer(t, f), data, when + ", T " + t + " and F " + f);
    }

    private static void isJMeters(JsonNode a, ReportData data, String when) {
        StringBuilder differences = new StringBuilder();
        for (SamplerStatistics s : data.getSamplerStatistics()) {
            JsonNode jmeter = a.get("samplers").get(s.getSamplerName());
            boolean same = jmeter == null ? Double.isNaN(s.getApdexScore())
                    : Math.abs(jmeter.asDouble() - s.getApdexScore()) <= THE_SCORE_ITSELF;
            if (!same) {
                differences.append('\n').append(s.getSamplerName()).append(": ").append(s.getApdexScore())
                        .append(", JMeter's report ").append(jmeter);
            }
        }
        double run = OverallMetrics.of(data).getApdex();
        if (Math.abs(a.get("total").asDouble() - run) > THE_SCORE_ITSELF) {
            differences.append("\nthe whole run: ").append(run).append(", JMeter's report ").append(a.get("total"));
        }
        assertEquals(a.get("samplers").size() + 1, data.getSamplerStatistics().size(), when
                + ": JMeter's, and the transaction that never had a request inside");
        assertEquals("", differences.toString(), when);
    }

    private ReportData parsed() throws IOException {
        return parsed(RESULTS);
    }

    private ReportData parsed(File results) throws IOException {
        ReportConfiguration config = new ReportConfiguration();
        config.setReportTitle("Known answers");
        return ReportRebuild.parse(results, config, props::get);
    }

    @Test
    void withNothingSetTheScoresAreJMetersDefaults() throws Exception {
        isJMeters(500, 1500, parsed(), "nothing set");
    }

    @Test
    void jmetersTwoPropertiesAreRead() throws Exception {
        for (JsonNode a : answers) {
            int t = a.get("satisfiedThreshold").asInt();
            int f = a.get("toleratedThreshold").asInt();
            props.put(JMETER_T, String.valueOf(t));
            props.put(JMETER_F, " " + f + " ");
            isJMeters(t, f, parsed(), "JMeter's two properties");
        }
    }

    @Test
    void thisPluginsPropertyOverridesTAndLeavesF() throws Exception {
        props.put(OVERRIDE, "1000");
        isJMeters(1000, 1500, parsed(), "the override alone");
        props.put(JMETER_T, "700");
        isJMeters(1000, 1500, parsed(), "the override over JMeter's T");
        props.put(OVERRIDE, "1500");
        isJMeters(1500, 1500, parsed(), "an override equal to F: usable, with nothing between them");
        props.put(OVERRIDE, "2000");
        props.put(JMETER_F, "8000");
        isJMeters(2000, 8000, parsed(), "an override above the default F, with F set above it");
    }

    /** A value that cannot be used: a warning that names it and says what is used, and the next value in line. */
    @Test
    void aValueThatCannotBeUsedIsWarnedAboutAndTheNextOneTakesItsPlace() throws Exception {
        for (String bad : new String[] {"0", "-5", "fast", "NaN", "Infinity"}) {
            fallsBack(500, 1500, OVERRIDE + "=" + bad, OVERRIDE, bad);
            fallsBack(300, 1200, OVERRIDE + "=" + bad, OVERRIDE, bad, JMETER_T, "300", JMETER_F, "1200");
            fallsBack(500, 1500, JMETER_T + "=" + bad, JMETER_T, bad);
            fallsBack(500, 1500, JMETER_F + "=" + bad, JMETER_F, bad);
            fallsBack(1000, 1500, JMETER_F + "=" + bad, OVERRIDE, "1000", JMETER_F, bad);
        }
    }

    @Test
    void aTAboveFIsWarnedAboutAndFallsBack() throws Exception {
        // The override gives way to JMeter's pair, JMeter's own pair to its defaults
        fallsBack(500, 1500, OVERRIDE + "=2000", OVERRIDE, "2000");
        fallsBack(300, 1200, OVERRIDE + "=1201", OVERRIDE, "1201", JMETER_T, "300", JMETER_F, "1200");
        fallsBack(500, 1500, JMETER_T + "=2000", JMETER_T, "2000");
        fallsBack(500, 1500, JMETER_F + "=400", JMETER_F, "400");
        fallsBack(1000, 1500, JMETER_T + "=2000", JMETER_T, "2000", OVERRIDE, "1000");
    }

    private void fallsBack(int t, int f, String named, String... settings) throws Exception {
        props.clear();
        for (int i = 0; i < settings.length; i += 2) {
            props.put(settings[i], settings[i + 1]);
        }
        List<String> warnings = new ArrayList<>();
        ReportData data = warningsInto(warnings, this::parsed);
        isJMeters(t, f, data, props.toString());
        assertEquals(1, warnings.size(), props + ": one warning, " + warnings);
        assertTrue(warnings.get(0).contains(named), props + ": " + warnings);
        assertTrue(warnings.get(0).contains("the Apdex uses T " + t + " ms, F " + f + " ms"),
                props + ": says what is used instead, " + warnings);
    }

    @Test
    void aValueThatCanBeUsedIsNotWarnedAbout() throws Exception {
        props.put(OVERRIDE, "1500");
        props.put(JMETER_T, "300");
        props.put(JMETER_F, "1500");
        List<String> warnings = new ArrayList<>();
        warningsInto(warnings, this::parsed);
        assertEquals(List.of(), warnings);
    }

    private interface Work<T> {
        T run() throws Exception;
    }

    private static <T> T warningsInto(List<String> warnings, Work<T> work) throws Exception {
        Logger logger = (Logger) LogManager.getLogger(ReportConfiguration.class.getName());
        AbstractAppender capture = new AbstractAppender("apdex-capture", null, null, true, Property.EMPTY_ARRAY) {
            @Override
            public void append(LogEvent event) {
                if (event.getLevel() == Level.WARN) {
                    warnings.add(event.getMessage().getFormattedMessage());
                }
            }
        };
        capture.start();
        Level was = logger.getLevel();
        logger.addAppender(capture);
        logger.setLevel(Level.WARN);
        try {
            return work.run();
        } finally {
            logger.removeAppender(capture);
            logger.setLevel(was);
            capture.stop();
        }
    }

    // ---- the other ways in ----

    @Test
    void runDataIsScoredByTheSameThresholds() throws Exception {
        isJMeters(300, 1200, throughRunData(RESULTS), "from run data");
    }

    /** The results file as run data, as webinsight.report.rundata writes it, and a report built from that alone. */
    private ReportData throughRunData(File results) throws Exception {
        props.put("webinsight.report.rundata", "true");
        ReportConfiguration first = ReportRebuild.configuration(Files.createDirectories(work.resolve("jtl")).toFile(),
                props::get, w -> { });
        ReportRebuild.parse(results, first, props::get);
        File runData = first.getRunDataRecorder().publish(first.getOutputDirectory(), "known.html");
        props.clear();
        props.put(JMETER_T, "300");
        props.put(JMETER_F, "1200");
        ReportConfiguration second = ReportRebuild.configuration(Files.createDirectories(work.resolve("run")).toFile(),
                props::get, w -> { });
        return ReportRebuild.parseRunData(runData, second, props::get);
    }

    @Test
    void theListenerScoresTheRunByTheSameThresholds() throws Exception {
        for (int[] pair : new int[][] {{500, 1500}, {300, 1200}}) {
            List<SampleResult> samples = new ArrayList<>();
            for (String[] row : rowsOf(RESULTS)) {
                samples.add(sampleOf(row));
            }
            File out = theListenersReport(samples, pair[0], pair[1]);
            JsonNode json = new ObjectMapper().readTree(new File(out, "web-insight-report.json"));
            JsonNode jmeter = answer(pair[0], pair[1]).get("samplers");
            assertEquals(jmeter.size() + 1, json.get("samplers").size(), "JMeter's, and Voucher");
            for (JsonNode s : json.get("samplers")) {
                String where = s.get("name") + " in web-insight-report.json, T " + pair[0] + " and F " + pair[1];
                if (jmeter.has(s.get("name").asText())) {
                    assertEquals(jmeter.get(s.get("name").asText()).asDouble(), s.get("apdex").asDouble(),
                            THREE_DECIMALS, where);
                } else {
                    assertTrue(s.get("apdex").isNull(), where + ": no score, as JMeter gives it no row");
                }
            }
        }
    }

    /** The folder of the report the listener writes at the end of a run of {@code samples}. */
    private File theListenersReport(List<SampleResult> samples, int t, int f, String... more) throws Exception {
        Map<String, String> given = new HashMap<>(Map.of(NonZeroExit.FAIL_ON_ERROR, "false",
                JMETER_T, String.valueOf(t), JMETER_F, String.valueOf(f)));
        for (int i = 0; i < more.length; i += 2) {
            given.put(more[i], more[i + 1]);
        }
        Map<String, String> before = new HashMap<>();
        // What the listener leaves for the exporter of its own JMeter: an export of a later test would read it as its own
        for (String left : List.of(WebInsightDataExporter.RESOLVED_FILENAME_PROPERTY,
                WebInsightDataExporter.RESOLVED_TITLE_PROPERTY, WebInsightDataExporter.RESOLVED_ANNOTATIONS_PROPERTY,
                WebInsightDataExporter.RESOLVED_SERVER_ASSERTS_PROPERTY)) {
            before.put(left, JMeterUtils.getProperty(left));
        }
        given.forEach((name, value) -> {
            before.put(name, JMeterUtils.getProperty(name));
            JMeterUtils.setProperty(name, value);
        });
        File out = Files.createDirectories(work.resolve("listener-" + t)).toFile();
        try {
            WebInsightReportListener listener = new WebInsightReportListener();
            listener.setProperty(WebInsightReportListener.REPORT_OUTPUT_DIR, out.getPath());
            listener.testStarted("");
            samples.forEach(s -> listener.sampleOccurred(new SampleEvent(s, "Users")));
            listener.testEnded("");
        } finally {
            before.forEach((name, value) -> {
                if (value == null) {
                    JMeterUtils.getJMeterProperties().remove(name);
                } else {
                    JMeterUtils.setProperty(name, value);
                }
            });
        }
        return out;
    }

    private static List<String[]> rowsOf(File results) throws IOException {
        List<String[]> rows = new ArrayList<>();
        for (String line : Files.readAllLines(results.toPath(), StandardCharsets.UTF_8)) {
            if (!line.startsWith("timeStamp")) {
                // the comma in a transaction's quoted message is no separator
                rows.add(line.split(",(?=(?:[^\"]*\"[^\"]*\")*[^\"]*$)"));
            }
        }
        return rows;
    }

    /** A row of a results file as the sample it was. */
    private static SampleResult sampleOf(String[] row) {
        SampleResult r = SampleResult.createTestSample(Long.parseLong(row[0]),
                Long.parseLong(row[0]) + Long.parseLong(row[1]));
        r.setSampleLabel(row[2]);
        r.setResponseCode(row[3]);
        r.setResponseMessage(row[4].replace("\"", ""));
        r.setThreadName("Users 1-1");
        r.setSuccessful(Boolean.parseBoolean(row[7]));
        return r;
    }

    // ---- the run's score counts every row ----

    /** The samples of {@link #NESTED} as the listener receives them: what ran inside one is inside it, not after it. */
    private static List<SampleResult> nestedAsReceived() throws IOException {
        List<SampleResult> received = new ArrayList<>();
        SampleResult[] open = new SampleResult[4];
        int i = 0;
        for (String[] row : rowsOf(NESTED)) {
            int depth = DEPTHS[i++ % DEPTHS.length];
            open[depth] = sampleOf(row);
            if (depth == 0) {
                received.add(open[0]);
            } else {
                open[depth - 1].storeSubResult(open[depth], false);
            }
        }
        return received;
    }

    @Test
    void whatRanInsideASampleCountsInTheRunsScore() throws Exception {
        for (JsonNode a : nested.get("answers")) {
            props.put(JMETER_T, a.get("satisfiedThreshold").asText());
            props.put(JMETER_F, a.get("toleratedThreshold").asText());
            isJMeters(a, parsed(NESTED), "a results file with parent samples, " + props);
        }
        isJMeters(answer(nested.get("answers"), 300, 1200), throughRunData(NESTED), "the same from run data");
    }

    @Test
    void onlyTheScoreCountsWhatRanInsideASample() throws Exception {
        LiveStatisticsEngine engine = new LiveStatisticsEngine();
        WebInsightReportListener listener = new WebInsightReportListener();
        Field f = WebInsightReportListener.class.getDeclaredField("statsEngine");
        f.setAccessible(true);
        f.set(listener, engine);
        List<Long> times = new ArrayList<>();
        for (SampleResult s : nestedAsReceived()) {
            listener.sampleOccurred(new SampleEvent(s, "Users"));
            times.add(s.getTime());
        }
        OverallMetrics run = OverallMetrics.of(engine.buildReportData("t"));

        JsonNode received = nested.get("received");
        assertEquals(received.get("samples").asLong(), run.getTotalSamples());
        assertEquals(received.get("errors").asLong(), run.getTotalErrors());
        assertEquals(received.get("mean").asLong(), (long) run.getMean(), "JMeter cuts its decimals off");
        assertEquals(received.get("min").asLong(), run.getMin());
        assertEquals(received.get("max").asLong(), run.getMax());
        times.sort(null);
        assertEquals((times.get(8) + times.get(9)) / 2.0, run.getMedian(), 60, "the median of the 18, not of the 42");
        assertEquals(1417, run.getP99(), 60, "the slowest of the 18");
        assertEquals(answer(nested.get("answers"), 500, 1500).get("total").asDouble(), run.getApdex(), THE_SCORE_ITSELF);
    }

    /** What the listener receives inside a sample, JMeter writes to the results file as rows: one run, one score. */
    @Test
    void theListenersReportShowsJMetersScoreWhereverTheRunsScoreIsRead() throws Exception {
        for (JsonNode a : nested.get("answers")) {
            int t = a.get("satisfiedThreshold").asInt();
            Path rules = Files.writeString(work.resolve("rules.json"), "{\"assertions\":[{\"id\":\"run-apdex\","
                    + "\"target\":{\"scope\":\"overall\"},\"metric\":\"apdex\",\"fail\":{\"lt\":0.5}}]}");
            File out = theListenersReport(nestedAsReceived(), t, a.get("toleratedThreshold").asInt(),
                    "webinsight.report.annotations", rules.toString());

            String jmeter = String.format(java.util.Locale.ROOT, "%.3f", a.get("total").asDouble());
            JsonNode json = new ObjectMapper().readTree(new File(out, "web-insight-report.json"));
            assertEquals(nested.get("received").get("samples").asLong(), json.get("totalSamples").asLong());
            JsonNode rule = json.get("assertions").get(0);
            assertEquals(a.get("total").asDouble(), rule.path("attainment").path("actual").asDouble(), 0.005,
                    "the assert on the whole run, whose measured value this file writes with two decimals");
            assertEquals("PASS", rule.get("status").asText(), "over 0.5, which the score without the steps was not");
            String html = Files.readString(out.toPath().resolve("web-insight-report.html"), StandardCharsets.UTF_8);
            assertEquals(jmeter, scoreOnTheCard(html), "the Summary tab's card");
            assertTrue(html.contains("\\\"apdex\\\":" + jmeter + ",\\\"duration\\\"")
                    || html.contains("\"apdex\":" + jmeter + ",\"duration\""), "the Total row's, in the page's data");
        }
    }

    private static String scoreOnTheCard(String html) {
        String card = html.substring(html.indexOf("id=\"apdexCard\""));
        int badge = card.indexOf('>', card.indexOf("apdex-badge"));
        return card.substring(badge + 1, card.indexOf('<', badge));
    }

    @Test
    void thePageSaysWhatTheScoreCountsWhereItIsNotWhatTheSamplesCardCounts() throws Exception {
        String sentence = "The Apdex also counts the requests inside a transaction or another request, as JMeter&#39;s"
                + " HTML report does: 39 samples.";
        String html = page(NESTED);
        String note = html.substring(html.indexOf("id=\"apdexCountNote\""));
        assertEquals(sentence, note.substring(note.indexOf('>') + 1, note.indexOf("</p>")).trim());
        String card = html.substring(html.lastIndexOf('<', html.indexOf("id=\"apdexCard\"")));
        card = card.substring(0, card.indexOf('>'));
        assertTrue(card.contains("whatever its time. " + sentence), "the card's title: " + card);

        assertFalse(page(RESULTS).contains("id=\"apdexCountNote\""), "nothing ran inside another sample here");
    }

    // ---- the page names them ----

    @Test
    void thePageNamesTAndFOnTheCardAndInTheColumnsTitle() throws Exception {
        props.put(JMETER_T, "300");
        props.put(JMETER_F, "1200");
        String html = page();
        assertTrue(html.contains("T 300 ms, F 1200 ms"), "the card names both");
        String title = "Satisfied up to 300 ms (T, the toleration threshold), tolerating up to 1200 ms (F, the"
                + " frustration threshold). A failed sample is frustrated, whatever its time.";
        int column = html.indexOf("data-col-id=\"14\"");
        assertTrue(column > 0, "the Apdex column");
        String header = html.substring(html.lastIndexOf('<', column), html.indexOf("</th>", column));
        assertTrue(header.contains("title=\"" + title + "\""), "the column's title: " + header);
        int card = html.indexOf("id=\"apdexCard\"");
        assertTrue(html.substring(card, html.indexOf("</section>", card)).contains("title=\"" + title + "\""),
                "the card's title");
        assertTrue(html.contains("\\\"apdexThreshold\\\":300.0") || html.contains("\"apdexThreshold\":300.0"));
        assertTrue(html.contains("\\\"apdexToleratedThreshold\\\":1200.0")
                || html.contains("\"apdexToleratedThreshold\":1200.0"), "F in the page's data, beside T");
    }

    @Test
    void aTransactionThatNeverHadARequestInsideShowsNoScore() throws Exception {
        String html = page();
        String row = html.substring(html.indexOf("data-sampler=\"Voucher\""));
        row = row.substring(0, row.indexOf("</tr>"));
        assertTrue(row.contains("<span class=\"apdex-badge\">N/A</span>"), row);
    }

    @Test
    void aThresholdWithAFractionIsWrittenWithIt() throws Exception {
        props.put(OVERRIDE, "250.5");
        assertTrue(page().contains("T 250.5 ms, F 1500 ms"));
    }

    private String page() throws Exception {
        return page(RESULTS);
    }

    private String page(File results) throws Exception {
        ReportConfiguration config = ReportRebuild.configuration(work.toFile(), props::get, w -> { });
        ReportData data = ReportRebuild.parse(results, config, props::get);
        ReportArtifacts written = new WebInsightReportGenerator(config).generateReport(data);
        return Files.readString(written.html().toPath(), StandardCharsets.UTF_8);
    }
}
