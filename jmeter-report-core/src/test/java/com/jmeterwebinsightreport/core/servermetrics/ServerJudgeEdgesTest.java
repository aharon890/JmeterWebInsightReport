package com.jmeterwebinsightreport.core.servermetrics;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jmeterwebinsightreport.core.assertion.AssertionRule;
import com.jmeterwebinsightreport.core.assertion.AssertionStatus;
import com.jmeterwebinsightreport.core.assertion.AssertionTarget;
import com.jmeterwebinsightreport.core.assertion.NotJudged;
import com.jmeterwebinsightreport.core.assertion.Predicate;
import com.jmeterwebinsightreport.core.model.ReportData;
import com.jmeterwebinsightreport.core.model.SamplerStatistics;
import com.jmeterwebinsightreport.core.servermetrics.collect.Coverage;
import com.jmeterwebinsightreport.core.servermetrics.collect.ServerMetricsPayload;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The edges of the server judge that no other test held: each case here was a change of the code that every test let
 * pass (mutation testing, {@code test-plans/scripts/mutation-test.mjs java --scope judges}). Expected values are worked
 * out by hand from the documented rules.
 */
class ServerJudgeEdgesTest {

    private static final Reducer MAX = Reducer.of(Reducer.Kind.MAX);
    private static final Reducer MIN = Reducer.of(Reducer.Kind.MIN);

    /** One instance's points: a value a step, from {@code from}. */
    private static List<ServerMetricsPayload.Point> points(long from, long step, double... values) {
        List<ServerMetricsPayload.Point> out = new ArrayList<>();
        for (int i = 0; i < values.length; i++) {
            out.add(new ServerMetricsPayload.Point(from + i * step, values[i]));
        }
        return out;
    }

    /** A payload of one series "q" with these instances, its source collected at {@code step}. */
    @SafeVarargs
    private static ServerMetricsPayload payload(long step, ServerMetricsPayload.Window window,
                                                List<ServerMetricsPayload.Point>... instances) {
        ServerMetricsPayload p = new ServerMetricsPayload();
        p.setWindow(window);
        ServerMetricsPayload.SourceRecord source = new ServerMetricsPayload.SourceRecord();
        source.setId(ServerSource.COLLECTION_ID);
        source.setType("prometheus");
        source.setStatus("OK");
        source.setStepMillis(step);
        p.getSources().add(source);
        ServerMetricsPayload.SeriesRecord s = new ServerMetricsPayload.SeriesRecord();
        s.setSource(ServerSource.COLLECTION_ID);
        s.setQuery("q");
        s.setResolvedQuery("q");
        s.setStatus("OK");
        for (List<ServerMetricsPayload.Point> points : instances) {
            ServerMetricsPayload.InstanceRecord instance = new ServerMetricsPayload.InstanceRecord();
            instance.setLabels(Collections.singletonMap("instance", "i-" + s.getInstances().size()));
            instance.setPoints(points);
            s.getInstances().add(instance);
        }
        p.setSeries(new ArrayList<>(Collections.singletonList(s)));
        return p;
    }

    private static ServerMetricsPayload.Window window(long start, long end, Long rampUpEnd) {
        return new ServerMetricsPayload.Window(start, end, rampUpEnd);
    }

    private static ServerMetricsPayload.SeriesRecord only(ServerMetricsPayload p) {
        return p.getSeries().get(0);
    }

    private static ServerKpi.Builder kpi(Reducer reducer) {
        return ServerKpi.builder(ServerSource.COLLECTION_ID, "q").id("k").gate("server").reducer(reducer)
                .fail(Predicate.of(Predicate.Op.GT, 1000));
    }

    private static KpiResult judge(ServerKpi kpi, ServerMetricsPayload p, ReportData run) {
        ServerMetricsConfig config = ServerMetricsConfig.builder().kpi(kpi).build();
        return new ServerKpiEvaluator().evaluate(config, p, run).get(0);
    }

    // ---- the number ---------------------------------------------------------------------------------

    @Test
    void aBreachBudgetSetsAsideThatShareOfTheWorstPointsInEitherDirection() {
        ServerMetricsPayload p = payload(1000, null, points(0, 1000, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10));
        // 30 % of 10 points may be worse: three are set aside, so the 4th largest for a maximum, the 4th smallest for a minimum
        assertEquals(7, ServerKpiEvaluator.judgedActual(null, p, only(p), MAX.over(Reducer.Over.breachBudget(0.3)), Across.MAX), 0);
        assertEquals(4, ServerKpiEvaluator.judgedActual(null, p, only(p), MIN.over(Reducer.Over.breachBudget(0.3)), Across.MIN), 0);
        assertEquals(10, ServerKpiEvaluator.judgedActual(null, p, only(p), MAX.over(Reducer.Over.breachBudget(0)), Across.MAX), 0);
        assertEquals(1, ServerKpiEvaluator.judgedActual(null, p, only(p), MAX.over(Reducer.Over.breachBudget(1)), Across.MAX), 0);
        assertThrows(IllegalArgumentException.class, () -> Reducer.Over.breachBudget(-0.01));
        assertThrows(IllegalArgumentException.class, () -> Reducer.Over.breachBudget(1.01));
    }

    /** The vectors' budgetCases, which server-judge-edges.test.js runs over the page's judge too. */
    @Test
    void aBreachBudgetIsSpentOnlyWhenMoreThanThatShareOfThePointsIsInBreach() throws IOException {
        JsonNode cases;
        try (InputStream in = getClass().getResourceAsStream("/servermetrics/server-parity-vectors.json")) {
            cases = new ObjectMapper().readTree(in).get("budgetCases");
        }
        assertTrue(cases.size() >= 24, "the budget cases are gone");
        List<String> wrong = new ArrayList<>();
        for (JsonNode c : cases) {
            for (boolean high : new boolean[] {true, false}) {
                double[] values = new double[c.get(0).asInt()];
                for (int i = 0; i < values.length; i++) {
                    boolean inBreach = i < c.get(1).asInt();
                    values[i] = inBreach == high ? 95 : 10;
                }
                ServerKpi kpi = kpi((high ? MAX : MIN).over(Reducer.Over.breachBudget(c.get(2).asDouble())))
                        .fail(Predicate.of(high ? Predicate.Op.GT : Predicate.Op.LT, 50)).build();
                AssertionStatus expected = c.get(3).asBoolean() ? AssertionStatus.FAIL : AssertionStatus.PASS;
                AssertionStatus status = judge(kpi, payload(1000, null, points(0, 1000, values)), null).status();
                if (status != expected) {
                    wrong.add(c + (high ? " on max " : " on min ") + status);
                }
            }
        }
        assertEquals(Collections.emptyList(), wrong);
    }

    private static double percentile(double p, double... values) {
        return ServerKpiEvaluator.reduceOne(Reducer.percentile(p), points(0, 1000, values), 1000);
    }

    /** {@code n} values of which {@code peaks} are 95 and the others 10 to 39. */
    private static double[] withPeaks(int n, int peaks) {
        double[] values = new double[n];
        for (int i = 0; i < n; i++) {
            values[i] = i < peaks ? 95 : 10 + i % 30;
        }
        return values;
    }

    /** What StatCalculatorLong.getPercentPoint, the class of JMeter's Aggregate Report, answers for the same numbers. */
    @Test
    void aPercentileIsTheValueJMetersAggregateReportTakes() {
        double[] readings = new double[31];
        for (int i = 0; i < 31; i++) {
            readings[i] = i < 2 ? 95 : 8 + i;
        }
        assertEquals(25, percentile(50, readings), 0);
        assertEquals(37, percentile(90, readings), 0);
        assertEquals(38, percentile(95, readings), 0, "round(29.45) is the 29th of 31, not the 30th");
        assertEquals(95, percentile(99, readings), 0);
        assertEquals(4, percentile(90, 1, 2, 3, 4, 5), 0, "0.9f is a hair under 0.9, so 4.5 rounds down");
        assertEquals(1, percentile(0.1, 1, 2, 3, 4, 5), 0, "never below the smallest");
    }

    /** One peak in every 1,000 points is what p99.9 leaves out, at exactly 1,000 points too. */
    @Test
    void oneInAThousandIsLeftOutByP999AtWholeThousandsToo() {
        assertEquals(95, percentile(99.9, withPeaks(999, 2)), 0);
        for (int thousands = 1; thousands <= 3; thousands++) {
            assertEquals(39, percentile(99.9, withPeaks(thousands * 1000, thousands)), 0, thousands + ",000 points");
            assertEquals(39, percentile(99.9, withPeaks(thousands * 1000 + 1, thousands)), 0, thousands + ",001 points");
            assertEquals(95, percentile(99.9, withPeaks(thousands * 1000, thousands + 1)), 0, "one peak more");
        }
    }

    @Test
    void noPointsIsNoNumberAndTwoPointsAreASlope() {
        assertTrue(Double.isNaN(ServerKpiEvaluator.withinBudget(new ArrayList<>(), 0.05, true)));
        assertTrue(Double.isNaN(ServerKpiEvaluator.slopePerMinute(points(0, 1000, 5))), "one point has no slope");
        assertTrue(Double.isNaN(ServerKpiEvaluator.slopePerMinute(points(0, 0, 5, 7))), "two values at one moment");
        assertEquals(120, ServerKpiEvaluator.slopePerMinute(points(0, 1000, 5, 7)), 1e-9, "2 a second");
    }

    @Test
    void anInfiniteValueIsNoNumberForThePage() {
        ServerMetricsPayload p = payload(1000, null, points(0, 1000, 1, Double.POSITIVE_INFINITY));
        assertNull(ServerKpiEvaluator.judgedActual(null, p, only(p), MAX, Across.MAX));
        assertEquals(1, ServerKpiEvaluator.judgedActual(null, p, only(p), MIN, Across.MAX), 0);
    }

    /** server-judge-edges.test.js holds the page to the same words. */
    @Test
    void aMetricCollectedUnderAnotherQueryIsNotBlamedOnTheFile() {
        ServerMetricsPayload p = payload(1000, null, points(0, 1000, 1, 1));
        only(p).setMetric("deadlocks");
        ServerKpi.Builder asked = ServerKpi.builder(ServerSource.COLLECTION_ID, "new").id("k").gate("c").reducer(MAX)
                .fail(Predicate.of(Predicate.Op.GT, 0));
        for (Object[] c : new Object[][] {
                {"deadlocks", "the payload has deadlocks under another query, asked by another version of the report or"
                        + " for another match; re-run wir-collect"},
                {null, "the payload was collected against a file that did not declare this server assert; re-run wir-collect"},
                {"commits", "the payload was collected against a file that did not declare this server assert; re-run wir-collect"}}) {
            KpiResult r = new ServerKpiEvaluator().evaluate(
                    ServerMetricsConfig.builder().kpi(asked.metric((String) c[0]).build()).build(), p, null).get(0);
            assertEquals(NotJudged.INVALID_RULE, r.notJudged());
            assertEquals("no series was collected for query new - " + c[1], r.notJudgedDetail());
        }
    }

    // ---- which points are judged ---------------------------------------------------------------------

    @Test
    void theRampUpIsLeftOutOfEveryReadingUnlessTheFileKeepsIt() {
        // Instance 0 is high in the ramp-up only, instance 1 after it.
        ServerMetricsPayload p = payload(1000, window(0, 4000, 2000L),
                points(0, 1000, 90, 90, 1, 2, 1), points(0, 1000, 5, 5, 5, 50, 5));
        ServerMetricsPayload.SeriesRecord s = only(p);
        ServerMetricsConfig drop = ServerMetricsConfig.builder().excludeRampUp(true).build();
        ServerMetricsConfig keep = ServerMetricsConfig.builder().excludeRampUp(false).build();
        for (ServerMetricsConfig config : new ServerMetricsConfig[] {null, drop}) {
            assertEquals(3, ServerKpiEvaluator.judgedFigures(config, p, s).points(), "times, not points: two instances at one time count once");
            assertEquals(50, ServerKpiEvaluator.judgedActual(config, p, s, MAX, Across.MAX), 0);
            assertEquals(Collections.singletonList(1), ServerKpiEvaluator.decidingInstances(config, p, s, MAX, Across.MAX));
            assertEquals(Arrays.asList(1, 0), ServerKpiEvaluator.rankedInstances(config, p, s, MAX, Across.MAX));
        }
        assertEquals(5, ServerKpiEvaluator.judgedFigures(keep, p, s).points());
        assertEquals(90, ServerKpiEvaluator.judgedActual(keep, p, s, MAX, Across.MAX), 0);
        assertEquals(Collections.singletonList(0), ServerKpiEvaluator.decidingInstances(keep, p, s, MAX, Across.MAX));
        assertEquals(Arrays.asList(0, 1), ServerKpiEvaluator.rankedInstances(keep, p, s, MAX, Across.MAX));
    }

    @Test
    void aPayloadThatNamesNoWindowIsJudgedOverAllItsPoints() {
        ServerMetricsPayload p = payload(1000, null, points(0, 1000, 1, 1200, 3));
        assertEquals(1200, ServerKpiEvaluator.judgedActual(null, p, only(p), MAX, Across.MAX), 0);
        assertEquals(AssertionStatus.FAIL, judge(kpi(MAX).build(), p, null).status());
    }

    // ---- the instance a number came from ---------------------------------------------------------------

    @Test
    void theFirstOfEqualInstancesDecidesAndNoAcrossIsTheHighest() {
        ServerMetricsPayload p = payload(1000, null, points(0, 1000, 3, 4), points(0, 1000, 9, 9), points(0, 1000, 9, 9),
                points(0, 1000, 3, 4));
        ServerMetricsPayload.SeriesRecord s = only(p);
        assertEquals(Collections.singletonList(1), ServerKpiEvaluator.decidingInstances(null, p, s, MAX, Across.MAX));
        assertEquals(Collections.singletonList(0), ServerKpiEvaluator.decidingInstances(null, p, s, MAX, Across.MIN));
        assertEquals(Arrays.asList(1, 0), ServerKpiEvaluator.decidingInstances(null, p, s, MAX, Across.AVG));
        assertEquals(Collections.singletonList(1), ServerKpiEvaluator.decidingInstances(null, p, s, MAX, null));
        assertEquals(Arrays.asList(1, 2, 0, 3), ServerKpiEvaluator.rankedInstances(null, p, s, MAX, null));
        assertEquals(9, ServerKpiEvaluator.judgedActual(null, p, s, MAX, null), 0);
    }

    @Test
    void anInstanceTooShortForTheToleranceDecidesNothing() {
        // 3 s of instance 0 cannot hold a level for 4 s; instance 1 holds 5 for that long.
        ServerMetricsPayload p = payload(1000, null, points(0, 1000, 99, 99, 99), points(0, 1000, 5, 6, 7, 8, 9));
        Reducer held = MAX.over(Reducer.Over.sustainedFor(4000));
        assertEquals(Collections.singletonList(1), ServerKpiEvaluator.decidingInstances(null, p, only(p), held, Across.MAX));
        assertEquals(Collections.singletonList(1), ServerKpiEvaluator.rankedInstances(null, p, only(p), held, Across.MAX));
        assertEquals(5, ServerKpiEvaluator.judgedActual(null, p, only(p), held, Across.MAX), 0);
    }

    @Test
    void withNothingToReadNoInstanceIsNamed() {
        ServerMetricsPayload p = payload(1000, null, points(0, 1000, 1, 2));
        ServerMetricsConfig config = ServerMetricsConfig.none();
        ServerKpiEvaluator evaluator = new ServerKpiEvaluator();
        ServerKpi good = kpi(MAX).build(), elsewhere = ServerKpi.builder(ServerSource.COLLECTION_ID, "other").id("o").gate("server")
                .reducer(MAX).build();
        assertEquals(Collections.singletonList(0), evaluator.decidingInstances(good, config, p));
        assertEquals(Collections.singletonList(0), evaluator.rankedInstances(good, config, p));
        List<Integer> none = Collections.emptyList();
        for (ServerKpi kpi : new ServerKpi[] {null, elsewhere, kpi(null).build()}) {
            assertEquals(none, evaluator.decidingInstances(kpi, config, p));
            assertEquals(none, evaluator.rankedInstances(kpi, config, p));
        }
        assertEquals(none, evaluator.decidingInstances(good, null, p));
        assertEquals(none, evaluator.decidingInstances(good, config, null));
        assertEquals(none, evaluator.rankedInstances(good, null, p));
        assertEquals(none, evaluator.rankedInstances(good, config, null));
        Reducer offStep = MAX.over(Reducer.Over.sustainedFor(2500));
        assertEquals(none, ServerKpiEvaluator.rankedInstances(null, null, only(p), MAX, Across.MAX));
        assertEquals(none, ServerKpiEvaluator.rankedInstances(null, p, null, MAX, Across.MAX));
        assertEquals(none, ServerKpiEvaluator.rankedInstances(null, p, only(p), null, Across.MAX));
        assertEquals(none, ServerKpiEvaluator.rankedInstances(null, p, only(p), offStep, Across.MAX));
        // Not even where two points happen to lie that far apart: 2.5 s is no whole number of 1 s steps.
        List<ServerMetricsPayload.Point> uneven = points(0, 1000, 1, 2, 3);
        uneven.add(new ServerMetricsPayload.Point(2500, 4));
        ServerMetricsPayload enough = payload(1000, null, uneven);
        assertEquals(none, ServerKpiEvaluator.rankedInstances(null, enough, only(enough), offStep, Across.MAX));
        assertEquals(none, ServerKpiEvaluator.decidingInstances(null, enough, only(enough), offStep, Across.MAX));
        // An average has no level to hold for a time: no number, so no instance it could have come from.
        Reducer noLevel = Reducer.of(Reducer.Kind.AVG).over(Reducer.Over.sustainedFor(1000));
        assertEquals(none, ServerKpiEvaluator.rankedInstances(null, p, only(p), noLevel, Across.MAX));
        assertEquals(none, ServerKpiEvaluator.decidingInstances(null, p, only(p), noLevel, Across.MAX));
        assertEquals(none, ServerKpiEvaluator.decidingInstances(null, p, only(p), offStep, Across.MAX));
        assertEquals(0, new ServerKpiEvaluator().evaluate(null, p, null).size());
        assertEquals(0, new ServerKpiEvaluator().evaluate(config, null, null).size());
    }

    // ---- a tolerance and the spacing of the data --------------------------------------------------------

    @Test
    void dataTooShortForTheToleranceIsNoValueAndTheAssertIsNotBlamed() {
        // Collected at 1 s, the data has a point every 5 s: 30 s is six of those, but there are only 10 s of data.
        ServerKpi held = kpi(MAX.over(Reducer.Over.sustainedFor(30_000))).build();
        KpiResult tooShort = judge(held, payload(1000, null, points(0, 5000, 1, 2, 3)), null);
        assertEquals(NotJudged.NO_VALUE, tooShort.notJudged(), tooShort.notJudgedDetail());
        // One point has no spacing to blame either.
        KpiResult one = judge(held, payload(1000, null, points(0, 5000, 1)), null);
        assertEquals(NotJudged.NO_VALUE, one.notJudged(), one.notJudgedDetail());
        // 12 s is no whole number of 5 s: that is the assert's fault, and it says so.
        KpiResult offSpacing = judge(kpi(MAX.over(Reducer.Over.sustainedFor(12_000))).build(),
                payload(1000, null, points(0, 5000, 1, 2, 3, 4, 5, 6)), null);
        assertEquals(NotJudged.INVALID_RULE, offSpacing.notJudged());
        assertTrue(offSpacing.notJudgedDetail().contains("measured 5s spacing"), offSpacing.notJudgedDetail());
    }

    @Test
    void aSourceThatGivesNoStepIsJudgedByItsPoints() {
        ServerMetricsPayload p = payload(0, null, points(0, 1000, 5, 6, 7, 8, 9));
        Reducer held = MAX.over(Reducer.Over.sustainedFor(4000));
        assertEquals(5, ServerKpiEvaluator.judgedActual(null, p, only(p), held, Across.MAX), 0);
    }

    @Test
    void theSpacingIsTheMostCommonGapTheSmallerOfATieAndNeverNone() {
        long[] all = {Long.MIN_VALUE, Long.MAX_VALUE};
        ServerMetricsPayload tie = payload(1000, null, points(0, 1000, 1, 2), points(0, 5000, 1, 2));
        assertEquals(1000, ServerKpiEvaluator.measuredSpacing(only(tie), all));
        List<ServerMetricsPayload.Point> doubled = points(0, 0, 1, 2, 3);
        doubled.add(new ServerMetricsPayload.Point(4000, 4));
        assertEquals(4000, ServerKpiEvaluator.measuredSpacing(only(payload(1000, null, doubled)), all), "three at one moment");
    }

    @Test
    void anAverageOverItsLimitByTheFifteenthDigitFailsAndByTheSixteenthDoesNot() {
        // The averages are 0.300000000000001 and 0.3000000000000001: over 0.3 in the 15th digit, and in the 16th, which is noise.
        Reducer avg = Reducer.of(Reducer.Kind.AVG);
        Predicate limit = Predicate.of(Predicate.Op.GT, 0.3);
        double over = 0.300000000000002, noise = 0.3000000000000002;
        assertEquals(AssertionStatus.FAIL, judge(kpi(avg).fail(limit).build(), payload(1000, null, points(0, 1000, 0.3, over)), null).status());
        assertEquals(AssertionStatus.PASS, judge(kpi(avg).fail(limit).build(), payload(1000, null, points(0, 1000, 0.3, noise)), null).status());
        assertEquals(AssertionStatus.FAIL, judge(kpi(MAX).across(Across.AVG).fail(limit).build(),
                payload(1000, null, points(0, 1000, 0.3), points(0, 1000, over)), null).status(), "the average of two instances");
        assertEquals(AssertionStatus.PASS, judge(kpi(MAX).across(Across.AVG).fail(limit).build(),
                payload(1000, null, points(0, 1000, 0.3), points(0, 1000, noise)), null).status(), "the average of two instances");
    }

    @Test
    void anInstanceWithNoPointInTheJudgedTimeIsNotRankedWhateverTheReducer() {
        // The first instance has points before the run's window only: it measured nothing of the run.
        ServerMetricsPayload p = payload(1000, window(10_000, 12_000, null), points(0, 1000, 7, 7), points(10_000, 1000, 3, 4, 5));
        for (Reducer reducer : new Reducer[] {MAX, MIN, Reducer.of(Reducer.Kind.AVG), Reducer.of(Reducer.Kind.LAST), Reducer.of(Reducer.Kind.SLOPE)}) {
            for (Across across : new Across[] {Across.MAX, Across.MIN, Across.AVG}) {
                assertEquals(Collections.singletonList(1), ServerKpiEvaluator.rankedInstances(null, p, only(p), reducer, across),
                        reducer.key() + " " + across);
                assertEquals(Collections.singletonList(1), ServerKpiEvaluator.decidingInstances(null, p, only(p), reducer, across),
                        reducer.key() + " " + across);
            }
        }
    }

    // ---- a load condition -------------------------------------------------------------------------------

    private static ServerKpi underLoad(String sampler) {
        AssertionRule rule = AssertionRule.builder(AssertionTarget.sampler(sampler), "throughput").id("load")
                .fail(Predicate.of(Predicate.Op.LT, 10)).build();
        return kpi(MAX).load(new LoadCondition("requiresLoad", rule, Predicate.of(Predicate.Op.GTE, 10))).build();
    }

    @Test
    void aSeriesWhoseStatusIsUnknownGivesNoNumberBesideAMissedLoad() {
        SamplerStatistics slow = new SamplerStatistics();
        slow.setSamplerName("GET /");
        slow.setSampleCount(10);
        slow.setThroughput(4);
        ReportData run = new ReportData();
        run.setSamplerStatistics(new ArrayList<>(Collections.singletonList(slow)));
        ServerMetricsPayload p = payload(1000, null, points(0, 1000, 1, 2));
        KpiResult read = judge(underLoad("GET /"), p, run);
        assertEquals(NotJudged.LOAD_NOT_ACHIEVED, read.notJudged());
        assertEquals(2, read.pointsJudged(), "what the series measured is said beside the load");
        only(p).setStatus("FROM_THE_FUTURE");
        KpiResult unread = judge(underLoad("GET /"), p, run);
        assertEquals(NotJudged.LOAD_NOT_ACHIEVED, unread.notJudged());
        assertNull(unread.pointsJudged(), "a status this version does not know is not read");
        assertTrue(judge(underLoad("renamed"), p, run).notJudgedDetail().contains("requiresLoad was not judged - it "));
        AssertionRule noSuchMetric = AssertionRule.builder(AssertionTarget.overall(), "cpu").id("load")
                .fail(Predicate.of(Predicate.Op.LT, 10)).build();
        String why = judge(kpi(MAX).load(new LoadCondition("requiresLoad", noSuchMetric, Predicate.of(Predicate.Op.GTE, 10))).build(), p, run)
                .notJudgedDetail();
        assertTrue(why.contains(": ") && why.contains("cpu"), "a condition that could not be judged says what was wrong with it, not only that: " + why);
    }

    // ---- why a series has no points ------------------------------------------------------------------------

    @Test
    void aSeriesWithNoPointsSaysWhatIsKnownOfWhy() {
        ServerMetricsPayload p = payload(1000, null);
        only(p).setStatus("FAILED");
        ServerKpi kpi = kpi(MAX).build();
        assertEquals("the payload marks it FAILED and records no reason", judge(kpi, p, null).notJudgedDetail());
        p.getSources().get(0).setError("401 from the source");
        assertEquals("401 from the source", judge(kpi, p, null).notJudgedDetail());
        only(p).setError("one bad row");
        assertEquals("one bad row", judge(kpi, p, null).notJudgedDetail());
        p.getSources().clear();
        only(p).setError(null);
        assertEquals("the payload marks it FAILED and records no reason", judge(kpi, p, null).notJudgedDetail());

        ServerMetricsPayload csv = payload(1000, null);
        only(csv).setStatus("EMPTY");
        assertEquals("the query matched no series", judge(kpi, csv, null).notJudgedDetail());
        csv.getSources().get(0).setType("csv");
        assertEquals("the query matched no series", judge(kpi, csv, null).notJudgedDetail(), "a custom query has no component");
        only(csv).setComponent("server");
        only(csv).setMetric("connections.used.pct");
        assertEquals("no row of the CSV names component server, metric connections.used.pct", judge(kpi, csv, null).notJudgedDetail());
        only(csv).setMetric(null);
        assertEquals("no row of the CSV names component server, metric q", judge(kpi, csv, null).notJudgedDetail());
    }

    // ---- what an assert is told -----------------------------------------------------------------------------

    @Test
    void bandsThatCanNeverFireAreNamedAtTheirVeryEdge() {
        Predicate.Op[][] covered = {{Predicate.Op.GT, Predicate.Op.GT}, {Predicate.Op.GTE, Predicate.Op.GTE},
                {Predicate.Op.GT, Predicate.Op.GTE}, {Predicate.Op.GTE, Predicate.Op.GT},
                {Predicate.Op.LT, Predicate.Op.LT}, {Predicate.Op.LTE, Predicate.Op.LTE}};
        for (Predicate.Op[] ops : covered) {
            assertEquals(Collections.singletonList(KpiUsability.Reason.WARN_COVERED_BY_FAIL), reasons(
                    kpi(MAX).warn(Predicate.of(ops[0], 500)).fail(Predicate.of(ops[1], 500))), ops[0] + " beside " + ops[1]);
        }
        List<KpiUsability.Reason> none = Collections.emptyList();
        assertEquals(none, reasons(kpi(MAX).warn(Predicate.of(Predicate.Op.GTE, 500)).fail(Predicate.of(Predicate.Op.LTE, 500))));
        assertEquals(none, reasons(kpi(MAX).warn(Predicate.of(Predicate.Op.LTE, 500)).fail(Predicate.of(Predicate.Op.GTE, 500))));
        assertEquals(none, reasons(kpi(MAX).warn(Predicate.of(Predicate.Op.LT, 600)).fail(Predicate.of(Predicate.Op.LT, 500))));
        List<KpiUsability.Reason> negative = Collections.singletonList(KpiUsability.Reason.BAND_NEGATIVE_ONLY);
        assertEquals(negative, reasons(kpi(MAX).fail(Predicate.of(Predicate.Op.LT, 0))), "below 0");
        assertEquals(none, reasons(kpi(MAX).fail(Predicate.of(Predicate.Op.LTE, 0))), "at 0 it can fire");
        assertEquals(negative, reasons(kpi(MAX).fail(Predicate.of(Predicate.Op.LTE, -1))));
    }

    private static List<KpiUsability.Reason> reasons(ServerKpi.Builder kpi) {
        List<KpiUsability.Reason> out = new ArrayList<>();
        for (KpiUsability u : KpiUsability.check(kpi.build())) {
            out.add(u.reason());
        }
        return out;
    }

    @Test
    void anAbsentNameIsSaidToBeAbsentNotQuoted() {
        for (String absent : new String[] {null, " ", "(none)"}) {
            assertTrue(KpiUsability.undeclaredComponent(absent, "orders-db").reasonText().startsWith("names no component"));
        }
        assertTrue(KpiUsability.undeclaredComponent("orders", "orders-db").reasonText().startsWith("component 'orders' is not declared"));
        assertTrue(KpiUsability.unknownReducer(null).reasonText().startsWith("reduce.kind is missing"));
        assertTrue(KpiUsability.unknownReducer(" ").reasonText().startsWith("reduce.kind is missing"));
        assertNull(KpiUsability.withoutInvisibleEnds(null));
    }

    // ---- durations, windows, names --------------------------------------------------------------------------

    @Test
    void aDurationIsWrittenInItsLargestExactUnit() {
        assertEquals("1s", Durations.format(1000));
        assertEquals("1.1s", Durations.format(1100));
        assertEquals("900ms", Durations.format(900));
        assertEquals("1050ms", Durations.format(1050));
        assertEquals("NaN", Durations.percent(Double.NaN));
        assertEquals("7", Durations.percent(0.07));
    }

    @Test
    void aRateWindowIsFourScrapesOrAStepAndAScrape() {
        assertEquals("1m", RateWindow.forScrapeAndStep(15_000, 15_000).text());
        assertEquals("1m", RateWindow.forScrapeAndStep(15_000, 45_000).text(), "both are 60 s");
        assertEquals("75s", RateWindow.forScrapeAndStep(15_000, 60_000).text());
        for (String no : new String[] {null, "", "x", "0s", "1.5m", "99999999999999999999s"}) {
            assertNull(RateWindow.parseMillis(no), String.valueOf(no));
        }
        assertEquals(RateWindow.parse("4m"), RateWindow.of(240_000));
        assertEquals(RateWindow.parse("4m").hashCode(), RateWindow.of(240_000).hashCode());
        assertNotEquals(RateWindow.parse("4m"), RateWindow.of(60_000));
        assertEquals("4m", RateWindow.of(240_000).toString());
    }

    @Test
    void whatIsNotGivenIsReadAsAbsent() {
        assertNull(ServerGate.component("db", null, "postgres", null).match());
        assertNull(ServerGate.component("db", null, "postgres", "  ").match());
        assertEquals("db", ServerGate.of(" db ", null).label());
        assertThrows(IllegalArgumentException.class, () -> ServerGate.of(null, "x"));
        assertThrows(IllegalArgumentException.class, () -> ServerGate.of(" ", "x"));
        assertNull(ServerSource.Type.fromKey(null));
        assertEquals(ServerSource.Type.CSV, ServerSource.Type.fromKey(" CSV "));
        assertNull(ServerSource.CsvLayout.fromKey(null));
        assertNull(ServerSource.authProblem(null));
        assertNull(ServerSource.authProblem(Collections.<String, String>emptyMap()));
        assertNull(WhenNoData.fromKey(null));
    }

    @Test
    void anAssertWithNoNameIsNamedAfterWhatItJudges() {
        String source = ServerSource.COLLECTION_ID;
        assertEquals("orders-db-connections-used-pct",
                ServerKpi.builder(source, "q").gate("orders-db").metric("connections.used.pct").build().id());
        assertEquals("component-connections-used-pct", ServerKpi.builder(source, "q").metric("connections.used.pct").build().id());
        assertEquals("metrics-up", ServerKpi.builder(source, "up").build().id());
        assertEquals("source-up", ServerKpi.builder(null, "up").build().id());
        assertEquals("metrics-query", ServerKpi.builder(source, null).build().id());
        assertEquals("metrics-x", ServerKpi.builder(source, "{}").build().id());
        assertEquals("metrics-abcdefghijabcdefghijabcdefghijabcdefghij",
                ServerKpi.builder(source, "abcdefghijabcdefghijabcdefghijabcdefghijklm").build().id(), "40 letters of the query");
    }

    @Test
    void theOneSourceOfACollectionTakesNoUndeclaredComponentAlong() {
        ServerSource source = ServerSource.prometheus(ServerSource.COLLECTION_ID, "http://localhost:9090", 1000, 0, null);
        ServerMetricsConfig undeclared = ServerMetricsConfig.builder().kpi(kpi(MAX).build()).build();
        ServerMetricsConfig declared = ServerMetricsConfig.builder().gatesDeclared()
                .gate(ServerGate.component("db", null, "postgres", null)).kpi(kpi(MAX).gate("db").build()).build();
        assertEquals(undeclared.gates().keySet(), undeclared.withSource(source).gates().keySet());
        assertEquals(declared.gates().keySet(), declared.withSource(source).gates().keySet());
        assertFalse(declared.withSource(source).gates().containsKey(ServerGate.DEFAULT_ID));
    }

    @Test
    void figuresAreKeptWhenNoneAreGiven() {
        KpiResult r = KpiResult.of(kpi(MAX).build(), AssertionStatus.PASS, 1, null, 1, 1);
        Coverage.Figures none = null;
        assertEquals(r, r.withFigures(none));
    }
}
