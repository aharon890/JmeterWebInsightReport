package com.jmeterwebinsightreport.report.exporter;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jmeterwebinsightreport.core.model.OverallMetrics;
import com.jmeterwebinsightreport.core.model.ReportData;
import com.jmeterwebinsightreport.core.model.SamplerStatistics;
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
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The Apdex of a run is the one JMeter's HTML report gives for the same results file: its two thresholds, T and F, read
 * from JMeter's own properties, on every way a report is made. The answers in {@code test-plans/apdex-known-answers} are
 * JMeter's, one {@code jmeter -g} a pair of thresholds; nothing here is worked out by this plugin.
 */
class ApdexFollowsJMeterTest {

    private static final File KNOWN = new File("../test-plans/apdex-known-answers");
    private static final File RESULTS = new File(KNOWN, "results.jtl");
    private static final String OVERRIDE = "webinsight.apdex.threshold";
    private static final String JMETER_T = "jmeter.reportgenerator.apdex_satisfied_threshold";
    private static final String JMETER_F = "jmeter.reportgenerator.apdex_tolerated_threshold";
    /** The score is kept at three decimals, as JMeter's report writes it. */
    private static final double THREE_DECIMALS = 0.0005 + 1e-9;

    private static JsonNode answers;

    @TempDir
    Path work;

    private final Map<String, String> props = new HashMap<>();

    @BeforeAll
    static void loadTheAnswers() throws IOException {
        answers = new ObjectMapper().readTree(new File(KNOWN, "expected.json")).get("answers");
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
        for (JsonNode a : answers) {
            if (a.get("satisfiedThreshold").asInt() == t && a.get("toleratedThreshold").asInt() == f) {
                return a;
            }
        }
        throw new AssertionError("no answer of JMeter's for " + t + " and " + f);
    }

    /** Every score of the report beside JMeter's, the run's and each sampler's. */
    private static void isJMeters(int t, int f, ReportData data, String when) {
        JsonNode a = answer(t, f);
        StringBuilder differences = new StringBuilder();
        for (SamplerStatistics s : data.getSamplerStatistics()) {
            JsonNode jmeter = a.get("samplers").get(s.getSamplerName());
            boolean same = jmeter == null ? Double.isNaN(s.getApdexScore())
                    : Math.abs(jmeter.asDouble() - s.getApdexScore()) <= THREE_DECIMALS;
            if (!same) {
                differences.append('\n').append(s.getSamplerName()).append(": ").append(s.getApdexScore())
                        .append(", JMeter's report ").append(jmeter);
            }
        }
        double run = OverallMetrics.of(data).getApdex();
        if (Math.abs(a.get("total").asDouble() - run) > THREE_DECIMALS) {
            differences.append("\nthe whole run: ").append(run).append(", JMeter's report ").append(a.get("total"));
        }
        assertEquals(a.get("samplers").size() + 1, data.getSamplerStatistics().size(), when + ": JMeter's, and Voucher");
        assertEquals("", differences.toString(), when + ", T " + t + " and F " + f);
    }

    private ReportData parsed() throws IOException {
        ReportConfiguration config = new ReportConfiguration();
        config.setReportTitle("Known answers");
        return ReportRebuild.parse(RESULTS, config, props::get);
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
        Logger logger = (Logger) LogManager.getLogger(ReportRebuild.class.getName());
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
        // The results file as run data, as webinsight.report.rundata writes it, and a report built from that alone
        props.put("webinsight.report.rundata", "true");
        ReportConfiguration first = ReportRebuild.configuration(Files.createDirectories(work.resolve("jtl")).toFile(),
                props::get);
        ReportRebuild.parse(RESULTS, first, props::get);
        File runData = first.getRunDataRecorder().publish(first.getOutputDirectory(), "known.html");
        props.clear();
        props.put(JMETER_T, "300");
        props.put(JMETER_F, "1200");
        ReportConfiguration second = ReportRebuild.configuration(Files.createDirectories(work.resolve("run")).toFile(),
                props::get);
        isJMeters(300, 1200, ReportRebuild.parseRunData(runData, second, props::get), "from run data");
    }

    @Test
    void theListenerScoresTheRunByTheSameThresholds() throws Exception {
        for (int[] pair : new int[][] {{500, 1500}, {300, 1200}}) {
            Map<String, String> before = new HashMap<>();
            String[][] given = {{NonZeroExit.FAIL_ON_ERROR, "false"},
                    {JMETER_T, String.valueOf(pair[0])}, {JMETER_F, String.valueOf(pair[1])}};
            for (String[] p : given) {
                before.put(p[0], JMeterUtils.getProperty(p[0]));
                JMeterUtils.setProperty(p[0], p[1]);
            }
            File out = Files.createDirectories(work.resolve("listener-" + pair[0])).toFile();
            try {
                WebInsightReportListener listener = new WebInsightReportListener();
                listener.setProperty(WebInsightReportListener.REPORT_OUTPUT_DIR, out.getPath());
                listener.testStarted("");
                for (String line : Files.readAllLines(RESULTS.toPath(), StandardCharsets.UTF_8)) {
                    if (!line.startsWith("timeStamp")) {
                        // the comma in a transaction's quoted message is no separator
                        String[] row = line.split(",(?=(?:[^\"]*\"[^\"]*\")*[^\"]*$)");
                        listener.sampleOccurred(new SampleEvent(sampleOf(row), "Users"));
                    }
                }
                listener.testEnded("");
            } finally {
                for (String[] p : given) {
                    if (before.get(p[0]) == null) {
                        JMeterUtils.getJMeterProperties().remove(p[0]);
                    } else {
                        JMeterUtils.setProperty(p[0], before.get(p[0]));
                    }
                }
            }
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

    /** A row of {@code results.jtl} as the sample it was. */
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
        ReportConfiguration config = ReportRebuild.configuration(work.toFile(), props::get);
        ReportData data = ReportRebuild.parse(RESULTS, config, props::get);
        ReportArtifacts written = new WebInsightReportGenerator(config).generateReport(data);
        return Files.readString(written.html().toPath(), StandardCharsets.UTF_8);
    }
}
