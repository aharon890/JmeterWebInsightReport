package com.jmeterwebinsightreport.core.assertion;

import com.jmeterwebinsightreport.core.model.ErrorSummary;
import com.jmeterwebinsightreport.core.model.OverallMetrics;
import com.jmeterwebinsightreport.core.model.PercentileSource;
import com.jmeterwebinsightreport.core.model.ReportData;
import com.jmeterwebinsightreport.core.model.SamplerStatistics;
import com.jmeterwebinsightreport.core.model.TestMetadata;
import com.jmeterwebinsightreport.core.stats.LiveStatisticsEngine;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The edges of the client judge that no other test held: each case here was a change of the code that every test let
 * pass (mutation testing, {@code test-plans/scripts/mutation-test.mjs java --scope judges}). Expected values are worked
 * out by hand from the documented rules.
 */
class ClientJudgeEdgesTest {

    private static final double NONE = Double.NaN;

    private static SamplerStatistics sampler(String name, double p95) {
        SamplerStatistics s = new SamplerStatistics();
        s.setSamplerName(name);
        s.setSampleCount(100);
        s.setMedianResponseTime(p95 - 40);
        s.setPercentile90(p95 - 10);
        s.setPercentile95(p95);
        s.setPercentile99(p95 + 100);
        return s;
    }

    private static ReportData run(SamplerStatistics... stats) {
        ReportData d = new ReportData();
        d.setSamplerStatistics(new ArrayList<>(Arrays.asList(stats)));
        TestMetadata m = new TestMetadata();
        m.setDurationMillis(60_000);
        d.setMetadata(m);
        return d;
    }

    private static Predicate band(Predicate.Op op, double value) {
        return Predicate.of(op, value);
    }

    private static GateSummary judge(ReportData run, AssertionRule... rules) {
        return new AssertionEvaluator().evaluate(Arrays.asList(rules), run);
    }

    // ---- which samplers a rule judges ------------------------------------------------------------

    @Test
    void aGlobStartsAtTheStartOfTheNameAndEndsAtItsEnd() {
        ReportData run = run(sampler("POST /api/1", 100), sampler("RE-POST /api/1", 100), sampler("GET /health", 100),
                sampler("GET /healthz", 100));
        assertEquals(Collections.singletonList("POST /api/1"), AssertionTarget.match("POST /api/*", null).resolve(run));
        assertEquals(Collections.singletonList("GET /health"), AssertionTarget.match("*/health", null).resolve(run));
        assertEquals(Collections.singletonList("GET /health"), AssertionTarget.match("GET /health", null).resolve(run));
    }

    @Test
    void anAbsentPatternMatchesNothingAndAnAbsentListOfHiddenSamplersHidesNothing() {
        assertFalse(AssertionTarget.compile(null).matcher("GET /").matches());
        ReportData run = run(sampler("A", 100));
        run.setHiddenSamplers(null);
        assertEquals(Collections.singletonList("A"), AssertionTarget.match("*", null).resolve(run));
        assertEquals(Collections.emptyList(), AssertionTarget.samplers(null).resolve(run));
    }

    // ---- the number a rule judges -----------------------------------------------------------------

    /**
     * F-117: an Apdex is judged on the score itself, (satisfied + tolerating / 2) / samples, not on the three
     * decimals it is shown with (JMeter's HTML report writes toFixed(3), its dashboard.js). Each row is one sampler's
     * run, which is the whole run too, on its limit and just beside it.
     */
    @Test
    void anApdexIsJudgedOnTheScoreItselfNotOnTheThreeDecimalsShown() {
        Object[][] cases = {
            // satisfied, tolerating, frustrated, the band, its value, breached
            {19, 0, 1, Predicate.Op.LT, 0.95, false},     // 0.95, on its floor: lt does not breach
            {19, 0, 1, Predicate.Op.LTE, 0.95, true},     // and lte does
            {207, 0, 11, Predicate.Op.LT, 0.95, true},    // 207 / 218 = 0.949541, shown 0.950
            {96, 0, 5, Predicate.Op.LTE, 0.95, false},    // 96 / 101 = 0.950495, shown 0.950
            {2, 0, 1, Predicate.Op.LT, 0.667, true},      // 0.666667, shown 0.667
            {2, 0, 1, Predicate.Op.LT, 0.6666, false},
            {6, 0, 1, Predicate.Op.LTE, 0.857, false},    // 6 / 7 = 0.857143, shown 0.857
            {1101, 74, 25, Predicate.Op.LT, 0.9483, false},   // (1101 + 74 / 2) / 1200 = 0.948333, shown 0.948
            {1101, 74, 25, Predicate.Op.LT, 0.9484, true},
        };
        for (Object[] c : cases) {
            LiveStatisticsEngine engine = new LiveStatisticsEngine();
            long at = 1_700_000_000_000L;
            int[] milliseconds = {100, 1000, 5000};
            for (int kind = 0; kind < 3; kind++) {
                for (int i = 0; i < (Integer) c[kind]; i++) {
                    engine.recordSample("A", milliseconds[kind], true, 10, 10, at++, 1, 1);
                }
            }
            ReportData run = engine.buildReportData("t");
            for (AssertionTarget target : Arrays.asList(AssertionTarget.sampler("A"), AssertionTarget.overall())) {
                for (boolean warns : new boolean[] {false, true}) {
                    AssertionRule.Builder rule = AssertionRule.builder(target, "apdex").id("score");
                    Predicate band = band((Predicate.Op) c[3], (Double) c[4]);
                    AssertionStatus breached = warns ? AssertionStatus.WARN : AssertionStatus.FAIL;
                    assertEquals((Boolean) c[5] ? breached : AssertionStatus.PASS,
                            judge(run, (warns ? rule.warn(band) : rule.fail(band)).build()).status(),
                            Arrays.toString(c) + " on " + target);
                }
            }
        }
    }

    @Test
    void eachPercentileOfASamplerIsItsOwnStoredValue() {
        SamplerStatistics s = sampler("A", 500);
        ReportData run = run(s);
        assertEquals(460, MetricRef.parse("p50").valueFor(s, run), 0);
        assertEquals(490, MetricRef.parse("p90").valueFor(s, run), 0);
        assertEquals(500, MetricRef.parse("p95").valueFor(s, run), 0);
        assertEquals(600, MetricRef.parse("p99").valueFor(s, run), 0);
    }

    @Test
    void aWholeRunPercentileIsTheRunsOwn() {
        ReportData run = run(sampler("A", 500));
        run.setOverallP90(490);
        run.setOverallP95(500);
        OverallMetrics overall = OverallMetrics.of(run);
        assertEquals(490, MetricRef.parse("p90").valueForOverall(overall, run), 0);
        assertEquals(500, MetricRef.parse("p95").valueForOverall(overall, run), 0);
        AssertionRule rule = AssertionRule.builder(AssertionTarget.overall(), "p95").id("run")
                .fail(band(Predicate.Op.GT, 499)).build();
        assertEquals(AssertionStatus.FAIL, judge(run, rule).ruleResults().get(0).status());
    }

    @Test
    void aPercentileNoOneRecordedIsNoValueNeverZero() {
        SamplerStatistics s = sampler("A", 500);
        MetricRef tail = MetricRef.parse("p99.9");
        assertTrue(Double.isNaN(tail.valueFor(s, null)), "no run data");
        ReportData run = run(s);
        assertTrue(Double.isNaN(tail.valueFor(s, run)), "no distribution");
        run.attachPercentileSources(Collections.singletonMap("A", source(0, 0)), null);
        assertTrue(Double.isNaN(tail.valueFor(s, run)), "a distribution of nothing");
        run.attachPercentileSources(Collections.singletonMap("A", source(1, 777)), null);
        assertEquals(777, tail.valueFor(s, run), 0);
    }

    private static PercentileSource source(long count, double value) {
        return new PercentileSource() {
            @Override public double percentile(double percentile) { return value; }
            @Override public long sampleCount() { return count; }
        };
    }

    @Test
    void aMetricAskedOfTheWrongScopeOrOfNothingIsNoValueNeverZero() {
        SamplerStatistics s = sampler("A", 500);
        ReportData run = run(s);
        assertTrue(Double.isNaN(MetricRef.parse("duration").valueFor(s, run)), "a sampler has no duration");
        assertTrue(Double.isNaN(MetricRef.parse("stdDev").valueForOverall(OverallMetrics.of(run), run)));
        assertTrue(Double.isNaN(MetricRef.parse("p95").valueFor(null, run)));
        assertTrue(Double.isNaN(MetricRef.parse("p95").valueForOverall(null, run)));
    }

    private static ErrorSummary errors(String sampler, String code, long count, long topLevel) {
        ErrorSummary e = new ErrorSummary();
        e.setSamplerName(sampler);
        e.setResponseCode(code);
        e.setOccurrenceCount(count);
        e.setTopLevelOccurrenceCount(topLevel);
        return e;
    }

    @Test
    void theWholeRunsErrorsOfAKindLeaveOutTheOnesInsideATransaction() {
        // A ran on its own and inside a transaction, and failed only there: 0 of the run's own samples.
        SamplerStatistics a = sampler("A", 500);
        ReportData run = run(a);
        run.setErrorSummaries(Collections.singletonList(errors("A", "503", 5, 0)));
        OverallMetrics overall = OverallMetrics.of(run);
        assertEquals(0, MetricRef.parse("errorCount:code=5*").valueForOverall(overall, run), 0);
        assertEquals(5, MetricRef.parse("errorCount:code=5*").valueFor(a, run), 0);
        assertEquals(5, MetricRef.parse("errorRate:code=5*").valueFor(a, run), 0, "5 of 100 samples");
    }

    @Test
    void noErrorsAtAllIsZeroForACountAndForARate() {
        SamplerStatistics a = sampler("A", 500);
        ReportData run = run(a);
        run.setErrorSummaries(null);
        assertEquals(0, MetricRef.parse("errorCount:class=protocol").valueFor(a, run), 0);
        assertEquals(0, MetricRef.parse("errorRate:class=protocol").valueFor(a, run), 0);
        SamplerStatistics idle = sampler("idle", 0);
        idle.setSampleCount(0);
        ReportData none = run(idle);
        none.setErrorSummaries(new ArrayList<>());
        assertEquals(0, MetricRef.parse("errorRate:class=protocol").valueFor(idle, none), 0, "0 of 0, not NaN");
    }

    @Test
    void anErrorWithNoCodeMatchesNoCodeOfItsOwn() {
        SamplerStatistics a = sampler("A", 500);
        ReportData run = run(a);
        run.setErrorSummaries(Collections.singletonList(errors("A", null, 5, 5)));
        assertEquals(0, MetricRef.parse("errorCount:code=5*").valueFor(a, run), 0);
        assertEquals(5, MetricRef.parse("errorCount:code=*").valueFor(a, run), 0);
    }

    // ---- a metric's name --------------------------------------------------------------------------

    @Test
    void aSelectorOnAnUnknownMetricIsNoMetricAndTheReasonNamesTheWrongHalf() {
        assertNull(MetricRef.parse("cpu:class=protocol"));
        for (String countsNoErrors : new String[] {"mean", "throughput", "sampleCount", "p95"}) {
            assertNull(MetricRef.parse(countsNoErrors + ":class=protocol"), countsNoErrors);
            assertTrue(MetricRef.problemWith(countsNoErrors + ":code=5*").startsWith("'" + countsNoErrors + "' does not take a selector"));
        }
        assertTrue(MetricRef.problemWith("cpu:class=protocol").startsWith("'cpu' is not a metric"));
        assertTrue(MetricRef.problemWith(":class=protocol").startsWith("'' is not a metric"));
        assertTrue(MetricRef.problemWith("errorRate:=protocol").startsWith("a selector must be written key=value"));
        assertNull(MetricRef.problemWith("errorRate"), "no selector, so the general message is the right one");
        assertNull(MetricRef.problemWith("errorRate:class=protocol"));
        assertNull(MetricRef.problemWith("errorRate:code=5*"));
        assertNull(MetricRef.problemWith(null));
    }

    @Test
    void onlyANearNameIsSuggested() {
        assertNull(MetricRef.nearestName(null, false));
        assertNull(MetricRef.nearestName("  ", false));
        assertNull(MetricRef.nearestName("xy", false), "3 letters away from every metric");
        assertEquals("mean", MetricRef.nearestName("maen", false));
        assertEquals("p95", MetricRef.parse("p95.0").toString());
    }

    // ---- a verdict and its fold --------------------------------------------------------------------

    @Test
    void theWorseOfTwoStatusesWhateverTheirOrderAndNotJudgedLosesToAny() {
        AssertionStatus pass = AssertionStatus.PASS, warn = AssertionStatus.WARN, fail = AssertionStatus.FAIL;
        AssertionStatus not = AssertionStatus.NOT_JUDGED;
        AssertionStatus[] order = {null, not, pass, warn, fail};
        for (int i = 0; i < order.length; i++) {
            for (int j = 0; j < order.length; j++) {
                assertSame(order[Math.max(i, j)], AssertionStatus.worst(order[i], order[j]), order[i] + " and " + order[j]);
            }
        }
    }

    @Test
    void noNumberBreachesNoBand() {
        for (Predicate.Op op : Predicate.Op.values()) {
            assertFalse(band(op, 100).breaches(NONE), op + " 100");
        }
    }

    private static RuleResult result(Predicate warn, Predicate fail, AssertionStatus status, double... values) {
        AssertionRule.Builder rule = AssertionRule.builder(AssertionTarget.match("*", null), "p95").id("r");
        if (warn != null) rule.warn(warn);
        if (fail != null) rule.fail(fail);
        List<RuleResult.Match> matches = new ArrayList<>();
        for (int i = 0; i < values.length; i++) {
            matches.add(new RuleResult.Match("S" + i, values[i], status, status == AssertionStatus.WARN ? warn : fail));
        }
        return RuleResult.of(rule.build(), status, matches, matches.size());
    }

    @Test
    void theWorstMatchIsTheFurthestPastItsBandWhicheverWayTheBandPointsAndTheFirstOfATie() {
        AssertionStatus fail = AssertionStatus.FAIL;
        assertEquals("S1", result(null, band(Predicate.Op.GT, 10), fail, 11, 30, 30).worstJudged().samplerName());
        assertEquals("S1", result(null, band(Predicate.Op.GTE, 10), fail, 11, 30, 30).worstJudged().samplerName());
        assertEquals("S1", result(null, band(Predicate.Op.LT, 40), fail, 30, 11, 11).worstJudged().samplerName());
        assertEquals("S1", result(null, band(Predicate.Op.LTE, 40), fail, 30, 11, 11).worstJudged().samplerName());
        assertEquals("S1", result(null, null, AssertionStatus.PASS, 11, 30, 30).worstJudged().samplerName(), "no band: upward");
        assertEquals("S0", result(null, band(Predicate.Op.GT, 10), fail, 30, 30).worst().samplerName());
    }

    @Test
    void ofTwoRulesOnOneMetricTheEvidenceIsTheWorseOnesAndTheFirstsOnATie() {
        ReportData run = run(sampler("A", 500));
        AssertionTarget a = AssertionTarget.sampler("A");
        AssertionRule passes = AssertionRule.builder(a, "p95").id("passes").fail(band(Predicate.Op.GT, 900)).build();
        AssertionRule fails = AssertionRule.builder(a, "p95").id("fails").fail(band(Predicate.Op.GT, 400)).build();
        AssertionRule failsToo = AssertionRule.builder(a, "p95").id("fails-too").fail(band(Predicate.Op.GT, 300)).build();
        SamplerVerdicts verdicts = SamplerVerdicts.from(judge(run, passes, fails, failsToo));
        assertEquals("fails", verdicts.get("A").evidence("p95").rule().id());
        assertArrayEquals(new double[] {900, 400, 300}, verdicts.get("A").evidence("p95").bands());
        assertEquals(AssertionStatus.FAIL, verdicts.overallStatus());
        assertFalse(verdicts.get("A").isWholeRun());
    }

    @Test
    void theWholeRunsVerdictStaysTheWholeRunsAfterASecondRule() {
        ReportData run = run(sampler("A", 500));
        AssertionRule first = AssertionRule.builder(AssertionTarget.overall(), "p95").id("1").fail(band(Predicate.Op.GT, 900)).build();
        AssertionRule second = AssertionRule.builder(AssertionTarget.overall(), "mean").id("2").fail(band(Predicate.Op.GT, 900)).build();
        assertTrue(SamplerVerdicts.from(judge(run, first, second)).get(AssertionTarget.OVERALL_KEY).isWholeRun());
        assertTrue(SamplerVerdicts.builder().put("A", AssertionStatus.PASS, null).build().get("A").getMetricStatuses().isEmpty());
        assertNull(SamplerVerdicts.builder().build().overallStatus(), "nothing judged is no verdict");
    }

    // ---- what a rule is told ------------------------------------------------------------------------

    @Test
    void aWarnBandAtTheFailBandCanNeverFireInEitherDirectionAndTheReasonHasItsUnit() {
        Predicate.Op[][] same = {{Predicate.Op.GT, Predicate.Op.GT}, {Predicate.Op.GTE, Predicate.Op.GTE},
                {Predicate.Op.GT, Predicate.Op.GTE}, {Predicate.Op.GTE, Predicate.Op.GT},
                {Predicate.Op.LT, Predicate.Op.LT}, {Predicate.Op.LTE, Predicate.Op.LTE}};
        for (Predicate.Op[] ops : same) {
            List<Usability> found = Usability.check(AssertionRule.builder(AssertionTarget.sampler("A"), "p95").id("r")
                    .warn(band(ops[0], 500)).fail(band(ops[1], 500)).build());
            assertEquals(1, found.size(), ops[0] + " beside " + ops[1]);
            assertEquals(Usability.Reason.WARN_COVERED_BY_FAIL, found.get(0).reason());
            assertTrue(found.get(0).reasonText().contains("500 ms"), found.get(0).reasonText());
            assertEquals(found.get(0).reasonText(), found.get(0).explanation(), "nothing to add, so nothing added");
        }
        assertTrue(Usability.check(AssertionRule.builder(AssertionTarget.sampler("A"), "p95").id("r")
                .warn(band(Predicate.Op.GTE, 500)).fail(band(Predicate.Op.LTE, 500)).build()).isEmpty(), "a corridor");
        assertTrue(Usability.check(AssertionRule.builder(AssertionTarget.sampler("A"), "p95").id("r")
                .warn(band(Predicate.Op.LTE, 500)).fail(band(Predicate.Op.GTE, 500)).build()).isEmpty(), "a corridor");
    }

    @Test
    void onlyWhatTheLoaderSaidAlreadyIsNotSaidAgain() {
        for (Usability.Reason reason : Usability.Reason.values()) {
            boolean loaders = reason == Usability.Reason.UNREADABLE_TARGET || reason == Usability.Reason.BAND_UNREADABLE
                    || reason == Usability.Reason.RETIRED_KEY;
            Usability said = reason == Usability.Reason.UNREADABLE_TARGET
                    ? Usability.check(AssertionRule.builder(AssertionTarget.unusable("no target"), "p95").id("r")
                            .fail(band(Predicate.Op.GT, 1)).build()).get(0)
                    : reason == Usability.Reason.BAND_UNREADABLE ? Usability.unreadableBand("fail", "two operators")
                    : reason == Usability.Reason.RETIRED_KEY ? Usability.retiredKey("observe", "gone") : null;
            if (loaders) {
                assertEquals(reason, said.reason());
                assertTrue(said.loaderReported(), reason.name());
            }
        }
        assertFalse(Usability.check(AssertionRule.builder(AssertionTarget.sampler("A"), "p95").id("r").build())
                .get(0).loaderReported(), "a rule with no band is the validator's to report");
    }

    private static String finding(AssertionTarget target, ReportData run) {
        List<AssertionValidator.Finding> found = new AssertionValidator().validate(Collections.singletonList(
                AssertionRule.builder(target, "p95").id("r").fail(band(Predicate.Op.GT, 1)).build()), run);
        assertEquals(1, found.size(), found.toString());
        return found.get(0).message();
    }

    @Test
    void aTargetThatMatchedOnlyEmptyRowsSaysHowMany() {
        SamplerStatistics a = sampler("A", 1), b = sampler("B", 1);
        a.setSampleCount(0);
        b.setSampleCount(0);
        assertTrue(finding(AssertionTarget.sampler("A"), run(a, b)).contains("but it recorded no samples"));
        String two = finding(AssertionTarget.samplers(Arrays.asList("A", "B")), run(a, b));
        assertTrue(two.contains("matched A, B, but"), two);
        assertFalse(two.contains("it recorded"), two);
    }

    @Test
    void aMissingSamplerIsMatchedToTheNearestNameWithinThreeLettersTheFirstOfATie() {
        assertTrue(finding(AssertionTarget.sampler("GET /a"), run(sampler("GET /a2", 1), sampler("GET /a1", 1)))
                .contains("Did you mean \"GET /a2\"?"), "both one letter away: the first");
        assertTrue(finding(AssertionTarget.sampler("abcdef"), run(sampler("abcxyz", 1))).contains("Did you mean \"abcxyz\"?"),
                "three letters away");
        assertFalse(finding(AssertionTarget.sampler("ab"), run(sampler("GET /checkout", 1))).contains("Did you mean"));
        assertFalse(finding(AssertionTarget.sampler("wxyz"), run(sampler("qrs", 1))).contains("Did you mean"), "four");
        assertFalse(finding(AssertionTarget.samplers(Collections.singletonList("abcde")), run(sampler("abcdef", 1)))
                .contains("Did you mean"), "a list of names is not one name to correct");
    }

    @Test
    void twelveSamplersAreAllNamedAndTheThirteenthIsCounted() {
        SamplerStatistics[] twelve = new SamplerStatistics[12], thirteen = new SamplerStatistics[13];
        for (int i = 0; i < 13; i++) {
            if (i < 12) twelve[i] = sampler("sampler-" + i, 1);
            thirteen[i] = sampler("sampler-" + i, 1);
        }
        assertTrue(finding(AssertionTarget.sampler("checkout"), run(twelve)).endsWith("sampler-10, sampler-11"));
        assertTrue(finding(AssertionTarget.sampler("checkout"), run(thirteen)).endsWith("sampler-11 … and 1 more"));
    }

    @Test
    void twoFindingsAreOneWhenTheySayTheSameOfTheSameRule() {
        AssertionValidator.Severity error = AssertionValidator.Severity.ERROR;
        AssertionValidator.Finding one = AssertionValidator.finding(error, "r", "no band");
        assertEquals(one, AssertionValidator.finding(error, "r", "no band"));
        assertEquals(one.hashCode(), AssertionValidator.finding(error, "r", "no band").hashCode());
        assertNotEquals(one, AssertionValidator.finding(AssertionValidator.Severity.WARNING, "r", "no band"));
        assertNotEquals(one, AssertionValidator.finding(error, "s", "no band"));
        assertNotEquals(one, AssertionValidator.finding(error, "r", "no target"));
        assertNotEquals(one, "assertion 'r': no band");
    }

    // ---- how a target and a rule are written --------------------------------------------------------

    @Test
    void aTargetReadsAsItWasMeant() {
        assertEquals("A, B", AssertionTarget.samplers(Arrays.asList("A", "B")).describe());
        assertEquals("GET *", AssertionTarget.match("GET *", null).describe());
        assertEquals("unusable target", AssertionTarget.unusable(null).describe());
        // An exclude this plugin once wrote as a pattern reads as the name it stands for; a pattern of its author's stays.
        String[][] excludes = {
                {"GET /b", "GET /b"},
                {"regex:^GET \\/a\\.b$", "GET /a.b"},
                {"regex:^GET$", "GET"},
                {"regex:^a.b$", "regex:^a.b$"},
                {"regex:^ab\\$", "regex:^ab\\$"},
                {"regex:^GET", "regex:^GET"},
                {"GET$", "GET$"},
                {"regex:\\QGET /a.b\\E", "GET /a.b"},
                {"regex:\\Qa\\E\\\\E\\Qb\\E", "regex:\\Qa\\E\\\\E\\Qb\\E"},
                {"regex:\\Qa\\Qb\\E", "regex:\\Qa\\Qb\\E"},
                {"regex:\\QGET", "regex:\\QGET"},
                {"GET\\E", "GET\\E"}};
        for (String[] e : excludes) {
            assertEquals("* − " + e[1], AssertionTarget.match("*", Collections.singletonList(e[0])).describe(), e[0]);
        }
        assertEquals("* − GET /b, POST /c", AssertionTarget.match("*", Arrays.asList("GET /b", "POST /c")).describe());
        assertEquals("* − null", AssertionTarget.match("*", Collections.<String>singletonList(null)).describe());
    }

    @Test
    void anIdIsTheEndOfTheTargetsNameAndTheMetric() {
        assertEquals("api-v2-orders", AssertionTarget.sampler("GET /shop/api/v2/orders").slug());
        assertEquals("get-orders", AssertionTarget.sampler("GET /orders").slug());
        assertEquals("a-b", AssertionTarget.samplers(Arrays.asList("A", "B")).slug());
        assertEquals("group", AssertionTarget.samplers(null).slug());
        assertEquals("get-orders", AssertionTarget.match("regex:GET /orders.*", null).slug());
        assertEquals("rule", AssertionTarget.match(null, null).slug());
        assertEquals("rule", AssertionTarget.sampler("*").slug());
        assertEquals("abcdefghijklmnopqrstuvwxyzab", AssertionTarget.sampler("abcdefghijklmnopqrstuvwxyzabcdef").slug());
        assertEquals("get-orders-metric", AssertionRule.builder(AssertionTarget.sampler("GET /orders"), null).build().id());
        assertEquals("get-orders-p999", AssertionRule.builder(AssertionTarget.sampler("GET /orders"), "p99.9").build().id());
    }

    @Test
    void aNumberWrittenBesideNoBandIsRoundedOnly() {
        assertEquals(0, Digits.bands((Predicate[]) null).length);
        assertEquals(12.35, Digits.beside(12.3456, 2, (double[]) null), 0);
        assertSame(SamplerWords.JMETER, SamplerWords.of(null));
    }
}
