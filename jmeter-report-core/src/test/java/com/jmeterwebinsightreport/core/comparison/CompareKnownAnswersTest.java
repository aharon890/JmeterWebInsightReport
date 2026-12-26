package com.jmeterwebinsightreport.core.comparison;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jmeterwebinsightreport.core.model.ReportData;
import com.jmeterwebinsightreport.core.model.SamplerStatistics;
import com.jmeterwebinsightreport.core.parser.JtlParser;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The comparison of two hand-made results files, held to answers worked out by hand (M-WIR-BEHAVIOUR-03):
 * {@code test-plans/compare-known-answers/}, where {@code make-files.js} wrote {@code baseline.jtl} and
 * {@code current.jtl} and {@code expected.json} holds every figure and status, worked out from the design and the rules
 * of {@code docs/Tutorial/06-Compare-Tab.md}, never read off a report. Each sampler is one designed change: a change
 * exactly on each of the five limits and just over it, a sampler gone, a sampler new, a baseline of 0. The files are read
 * by the parser a {@code -g} run uses, so this is the comparison the CMPH fixture's page shows, judged under the
 * documented defaults and under the fixture's five thresholds.
 */
class CompareKnownAnswersTest {

    private static final File DIR = new File("../test-plans/compare-known-answers");
    private static final double TOLERANCE = 1e-9;

    private static JsonNode expected;
    private static ReportData baseline;
    private static ReportData current;

    @BeforeAll
    static void read() throws IOException {
        expected = new ObjectMapper().readTree(new File(DIR, "expected.json"));
        baseline = new JtlParser().parse(new File(DIR, "baseline.jtl"), "Baseline");
        current = new JtlParser().parse(new File(DIR, "current.jtl"), "Current");
    }

    private static ComparisonThresholds thresholds(String set) {
        JsonNode t = expected.path("thresholds").path(set);
        ComparisonThresholds th = new ComparisonThresholds();
        th.setP95PctChangeThreshold(t.path("p95").asDouble());
        th.setErrorRateChangeThreshold(t.path("errorRate").asDouble());
        th.setMeanPctChangeThreshold(t.path("mean").asDouble());
        th.setP99PctChangeThreshold(t.path("p99").asDouble());
        th.setThroughputPctChangeThreshold(t.path("throughput").asDouble());
        return th;
    }

    /** The page's word for a row (report.js comparisonStatus), with what the docs add: REMOVED is a regression, NEW is not. */
    private static String statusOf(ComparisonResult.SamplerDiff d) {
        if (d.isRemoved()) return d.isRegression() ? "REMOVED" : "REMOVED but not a regression";
        if (d.isNew()) return d.isRegression() ? "NEW but a regression" : "NEW";
        return d.isRegression() ? "REGRESSION" : "OK";
    }

    /** One side's figures as expected.json names them. */
    private static Map<String, Double> figuresOf(SamplerStatistics s) {
        Map<String, Double> f = new LinkedHashMap<>();
        f.put("samples", (double) s.getSampleCount());
        f.put("errors", (double) s.getErrorCount());
        f.put("mean", s.getMeanResponseTime());
        f.put("median", s.getMedianResponseTime());
        f.put("p90", s.getPercentile90());
        f.put("p95", s.getPercentile95());
        f.put("p99", s.getPercentile99());
        f.put("min", s.getMinResponseTime());
        f.put("max", s.getMaxResponseTime());
        f.put("throughput", s.getThroughput());
        return f;
    }

    /** Every difference between one side as read and the hand answer, as sentences. */
    private static List<String> sideDiffs(String where, SamplerStatistics got, JsonNode want) {
        List<String> out = new ArrayList<>();
        if (want == null || want.isNull()) {
            if (got != null) out.add(where + ": expected no samples, read " + got.getSampleCount());
            return out;
        }
        if (got == null) {
            out.add(where + ": expected samples, read none");
            return out;
        }
        Map<String, Double> f = figuresOf(got);
        for (JsonNode k : expected.path("figures")) {
            double w = want.path(k.asText()).asDouble();
            double g = f.get(k.asText());
            if (Math.abs(w - g) > TOLERANCE) out.add(where + " " + k.asText() + ": expected " + w + ", read " + g);
        }
        return out;
    }

    private static Map<String, ComparisonResult.SamplerDiff> diffsByName(ComparisonResult result) {
        Map<String, ComparisonResult.SamplerDiff> m = new LinkedHashMap<>();
        for (ComparisonResult.SamplerDiff d : result.getSamplerDiffs()) m.put(d.getSamplerName(), d);
        return m;
    }

    @Test
    void eachSidesFiguresAreTheHandAnswers() {
        ComparisonResult result = new ComparisonResult(baseline, current, thresholds("defaults"));
        Map<String, ComparisonResult.SamplerDiff> diffs = diffsByName(result);
        List<String> out = new ArrayList<>();
        for (JsonNode s : expected.path("samplers")) {
            String name = s.path("name").asText();
            ComparisonResult.SamplerDiff d = diffs.get(name);
            if (d == null) {
                out.add(name + ": no row in the comparison");
                continue;
            }
            out.addAll(sideDiffs(name + " baseline", d.getBaseline(), s.get("baseline")));
            out.addAll(sideDiffs(name + " current", d.getCurrent(), s.get("current")));
        }
        assertEquals(expected.path("samplers").size(), diffs.size(), "one row a sampler of either run: " + diffs.keySet());
        assertTrue(out.isEmpty(), out.size() + " differences: " + out);
    }

    @Test
    void everyStatusUnderTheDocumentedDefaultsIsTheHandAnswer() {
        assertStatuses("defaults");
    }

    @Test
    void everyStatusUnderTheFixturesFiveThresholdsIsTheHandAnswer() {
        assertStatuses("fixture");
    }

    @Test
    void aRegressionNamesEveryLimitItCrossedAndNoOther() {
        // The hand answer for each limit alone (expected.json's apply sets) is who crossed that limit with all five on
        Map<String, String> alone = new LinkedHashMap<>();
        alone.put(ComparisonResult.ERROR_RATE, "the error rate alone");
        alone.put(ComparisonResult.MEAN, "the mean alone");
        alone.put(ComparisonResult.P95, "P95 alone");
        alone.put(ComparisonResult.P99, "P99 alone");
        alone.put(ComparisonResult.THROUGHPUT, "the throughput alone");
        ComparisonResult result = new ComparisonResult(baseline, current, thresholds("fixture"));
        for (Map.Entry<String, String> e : alone.entrySet()) {
            List<String> want = new ArrayList<>();
            for (JsonNode set : expected.path("apply")) {
                if (e.getValue().equals(set.path("name").asText())) {
                    for (JsonNode n : set.path("regressions")) want.add(n.asText());
                }
            }
            List<String> got = new ArrayList<>();
            for (ComparisonResult.SamplerDiff d : result.getSamplerDiffs()) {
                if (d.getCrossed().contains(e.getKey())) got.add(d.getSamplerName());
            }
            Collections.sort(want);
            Collections.sort(got);
            assertTrue(!want.isEmpty(), "no hand answer for " + e.getValue());
            assertEquals(want, got, e.getKey());
        }
        for (ComparisonResult.SamplerDiff d : result.getSamplerDiffs()) {
            assertEquals(d.isRegression() && !d.isRemoved(), !d.getCrossed().isEmpty(), d.getSamplerName());
        }
    }

    private void assertStatuses(String set) {
        ComparisonResult result = new ComparisonResult(baseline, current, thresholds(set));
        Map<String, ComparisonResult.SamplerDiff> diffs = diffsByName(result);
        List<String> out = new ArrayList<>();
        for (JsonNode s : expected.path("samplers")) {
            String name = s.path("name").asText();
            ComparisonResult.SamplerDiff d = diffs.get(name);
            String want = s.path("status").path(set).asText();
            String got = d == null ? "(no row)" : statusOf(d);
            if (!want.equals(got)) out.add(name + ": " + want + " by hand, " + got + " judged");
        }
        String total = statusOf(result.getWholeRunDiff());
        String wantTotal = expected.path("total").path("status").path(set).asText();
        if (!wantTotal.equals(total)) out.add("the whole run: " + wantTotal + " by hand, " + total + " judged");
        assertTrue(out.isEmpty(), set + ": " + out.size() + " statuses differ: " + out);
    }

    @Test
    void theWholeRunOfEachSideIsTheHandAnswer() {
        ComparisonResult result = new ComparisonResult(baseline, current, thresholds("fixture"));
        ComparisonResult.SamplerDiff whole = result.getWholeRunDiff();
        List<String> out = new ArrayList<>();
        out.addAll(sideDiffs("whole run baseline", whole.getBaseline(), expected.path("total").get("baseline")));
        out.addAll(sideDiffs("whole run current", whole.getCurrent(), expected.path("total").get("current")));
        assertTrue(out.isEmpty(), out.size() + " differences: " + out);
    }
}
