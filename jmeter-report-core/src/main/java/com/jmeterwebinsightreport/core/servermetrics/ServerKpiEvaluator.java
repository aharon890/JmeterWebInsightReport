package com.jmeterwebinsightreport.core.servermetrics;

import com.jmeterwebinsightreport.core.assertion.AssertionEvaluator;
import com.jmeterwebinsightreport.core.assertion.AssertionStatus;
import com.jmeterwebinsightreport.core.assertion.AssertionTarget;
import com.jmeterwebinsightreport.core.assertion.Digits;
import com.jmeterwebinsightreport.core.assertion.NotJudged;
import com.jmeterwebinsightreport.core.assertion.Predicate;
import com.jmeterwebinsightreport.core.assertion.RuleResult;
import com.jmeterwebinsightreport.core.assertion.SamplerWords;
import com.jmeterwebinsightreport.core.model.ReportData;
import com.jmeterwebinsightreport.core.servermetrics.collect.Coverage;
import com.jmeterwebinsightreport.core.servermetrics.collect.ServerMetricsPayload;
import com.jmeterwebinsightreport.core.stats.ResponseTimeDistribution;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Turns the declared KPIs plus a collected payload into one {@link KpiResult} per KPI — the
 * server-side {@code AssertionEvaluator}, with the collection step the client does not have.
 *
 * <h2>Order of decisions</h2>
 *
 * <ol>
 *   <li>{@code enabled: false} → NOT_JUDGED / DISABLED.</li>
 *   <li>{@link KpiUsability#refusal} → NOT_JUDGED / INVALID_RULE (unknown source, unknown
 *       reducer, no bands, a tolerance on a reducer that has no level to hold, …).</li>
 *   <li>{@code requiresLoad} (the KPI's, else the block's default; C5): the condition judged by the
 *       client judge over the run's samplers. Not met → NOT_JUDGED / LOAD_NOT_ACHIEVED, quoting the
 *       number measured; decided nothing (its target matched no sampler) → the same reason, saying it
 *       was not judged rather than that a load was missed. A condition that cannot be read was refused
 *       by the mapper, as INVALID_RULE in the step above.</li>
 *   <li>The series by {@code (source, query as written)}: none collected → INVALID_RULE ("the
 *       payload was collected against an older file — re-collect"); a
 *       {@link CollectionStatus} with a reason → that reason (SOURCE_FAILED, NO_MATCH), with the error as
 *       detail. An older payload's INSUFFICIENT is no reason (spec 007, FR-002): it is judged as below.</li>
 *   <li>What the result stands on (spec 007, FR-004): {@link Coverage#over} the judged window, on the row's
 *       spacing ({@link Coverage#spacingFor}: a given step, else the series' own, else an asked one). Every
 *       result from here on carries the figures.</li>
 *   <li>The block's {@code collection.coverageFloor}, when the file sets one (spec 007, FR-005; there is no
 *       default): coverage below it, a spacing that could not be read, or no point at all → NOT_JUDGED /
 *       LOW_COVERAGE, in one of three sentences.</li>
 *   <li>A {@code sustainedFor} that is not a whole number of the collection's steps → INVALID_RULE.</li>
 *   <li>The points (spec 006, C7): {@link KpiResult#pointsJudged()}, the figures' points. Fewer than the run's
 *       {@code webinsight.report.server.minimumpoints} → NOT_JUDGED / TOO_FEW_POINTS, naming both numbers. No
 *       minimum, no check.</li>
 *   <li>The number: per instance, the points inside the judged window reduced as the KPI says;
 *       then {@link Across} the instances. No point in the window, or a reducer with nothing to
 *       say → NOT_JUDGED / NO_VALUE.</li>
 *   <li>{@code fail} before {@code warn}, on the number, through {@link Predicate#breaches} —
 *       exactly as the client. {@link #judge} is the only producer of PASS, WARN or FAIL.</li>
 * </ol>
 *
 * <p>A not-judged result under LOAD_NOT_ACHIEVED, LOW_COVERAGE or TOO_FEW_POINTS still carries the number its
 * series measured over the judged window (spec 007, FR-006, {@link KpiResult#withMeasured}); it decides nothing.
 *
 * <h2>The window</h2>
 *
 * <p>The payload's, minus {@code [start, rampUpEnd]} when the run declared a ramp-up and the
 * block's {@code collection.excludeRampUp} is true (the default). A point at {@code rampUpEnd}
 * itself is steady state. Pre- and cool-down windows are v2+ (delivery plan D9).
 *
 * <h2>The reducers</h2>
 *
 * <p>{@code max}, {@code min}, {@code avg}, {@code last} as named; {@code pN} the point at rank
 * {@code round(n × p)}, as JMeter's Aggregate Report and the response times ({@link ResponseTimeDistribution#rank});
 * {@code slope} by least squares over the window in units <em>per minute</em>. A tolerance:
 * {@code sustainedFor d} on {@code max} is the highest level held for at least {@code d} —
 * {@code max} over every window start of {@code min} of the values in {@code [t, t + d]},
 * counting only windows whose <em>samples</em> span {@code d} (a sample at {@code t} and one at
 * {@code t + d} or later) — and the mirror on {@code min}; {@code breachBudget b} sets aside the
 * most samples that are no more than {@code b} of them, the highest on {@code max} and the lowest on
 * {@code min}, and is the worst of the others ({@link #withinBudget}). A {@code d} no longer than one
 * step is the plain reducer.
 *
 * <p>Both tolerances count the samples the series carries, not wall-clock time. A window with a
 * missing scrape inside it still spans {@code d}, so the gap is bridged: the level is taken over
 * the samples that are there, and a breach on both sides of the hole reads as held across it.
 * {@code breachBudget}'s denominator is likewise the samples present, not the window's length
 * divided by the step. That is what PromQL's {@code *_over_time} functions do, and a
 * {@code query_range} answer rarely has interior gaps; coverage is where a sparse series shows
 * (D28). Java and the browser mirror agree on this, and the vectors pin it.
 *
 * <p>What {@code server-parity-vectors.json} pins, vector first: the browser mirror (M6) has to
 * reproduce every number here, so none of them is defined by this class alone.
 */
public final class ServerKpiEvaluator {

    /** The run's word for a sampler, handed to the client judge a {@code requiresLoad} condition is judged by. */
    private final SamplerWords words;

    /** The run's {@code webinsight.report.server.minimumpoints}, or null for none (spec 006, C7). */
    private final Integer minimumPoints;

    /** An evaluator whose sentences say "sampler", as a JMeter run's do. */
    public ServerKpiEvaluator() {
        this(SamplerWords.JMETER);
    }

    /** An evaluator whose sentences name a sampler in the run's own word: "request" on a k6 run. */
    public ServerKpiEvaluator(SamplerWords words) {
        this(words, null);
    }

    /**
     * As above, under the run's {@code webinsight.report.server.minimumpoints} (spec 006, C7): an assert whose
     * judged window holds fewer step slots with a point is NOT_JUDGED / TOO_FEW_POINTS. Null for no minimum.
     */
    public ServerKpiEvaluator(SamplerWords words, Integer minimumPoints) {
        this.words = words == null ? SamplerWords.JMETER : words;
        this.minimumPoints = minimumPoints;
    }

    /**
     * Evaluate every KPI against the payload. An absent payload judges nothing and returns an empty list.
     *
     * @param run the run a {@code requiresLoad} condition is judged over, or null for none (the condition then
     *            matches nothing, and the KPIs that need one are LOAD_NOT_ACHIEVED)
     */
    public List<KpiResult> evaluate(ServerMetricsConfig config, ServerMetricsPayload payload, ReportData run) {
        List<KpiResult> results = new ArrayList<>();
        if (config == null || payload == null) {
            return results;
        }
        ReportData judgedOver = run != null ? run : new ReportData();
        long[] window = judgedWindow(config, payload.getWindow());
        for (ServerKpi kpi : config.kpis()) {
            // Spec 009: a NO DATA result read through the assert's whenNoData; every other result as it is.
            KpiResult result = evaluateOne(kpi, config, payload, judgedOver, window).readThroughWhenNoData();
            results.add(result.figures() == null ? result : result.withReadAs(
                    payload.findByQuery(kpi.source(), kpi.query(), kpi.gate()).getReadAs()));
        }
        return results;
    }

    private KpiResult evaluateOne(ServerKpi kpi, ServerMetricsConfig config, ServerMetricsPayload payload,
                                  ReportData run, long[] window) {
        if (!kpi.enabled()) {
            return KpiResult.notJudged(kpi, NotJudged.DISABLED);
        }
        KpiUsability refusal = KpiUsability.refusal(kpi);
        if (refusal != null) {
            return KpiResult.notJudged(kpi, NotJudged.INVALID_RULE, refusal.reasonText());
        }

        KpiResult blocked = loadBlocks(kpi, run);
        ServerMetricsPayload.SeriesRecord series = payload.findByQuery(kpi.source(), kpi.query(), kpi.gate());
        if (blocked != null) {
            // The load decides first; what the series measured is said beside it, when it can be read.
            return series == null || !returnedPoints(series) ? blocked
                    : standing(blocked, kpi, series, payload, window);
        }
        if (series == null) {
            // No source in the sentence: a collection has one (C8), so naming it says nothing.
            return KpiResult.notJudged(kpi, NotJudged.INVALID_RULE, "no series was collected for query "
                    + kpi.query() + " - " + (payload.holdsMetric(kpi.source(), kpi.metric(), kpi.gate())
                    ? "the payload has " + kpi.metric() + " under another query, asked by another version of the "
                    + "report or for another match; re-run wir-collect"
                    : "the payload was collected against a file that did not declare "
                    + "this server assert; re-run wir-collect"));
        }
        double coverage = series.getCoverage() == null ? Double.NaN : series.getCoverage();
        int instances = instancesInWindow(series, window);
        CollectionStatus status;
        try {
            status = series.collectionStatus();
        } catch (IllegalArgumentException unknownWireName) {
            return KpiResult.notJudged(kpi, NotJudged.SOURCE_FAILED,
                    "the payload carries a series status '" + series.getStatus() + "' this version does not know",
                    coverage, instances);
        }
        NotJudged reason = status.toReason();
        if (reason != null) {
            return KpiResult.notJudged(kpi, reason, collectionDetail(status, series, config, payload),
                    coverage, instances);
        }

        long step = stepOf(payload, kpi.source());
        Coverage.Figures figures = figuresOf(series, payload, window);
        int points = figures.points();
        String low = belowTheFloor(config.coverageFloor(), figures);
        if (low != null) {
            return measured(KpiResult.notJudged(kpi, NotJudged.LOW_COVERAGE, low, Double.NaN, instances)
                    .withFigures(figures), kpi, series, window, step);
        }
        KpiResult unanswerable = sustainedNeedsWholeSteps(kpi, step);
        if (unanswerable != null) {
            return unanswerable.withFigures(figures);
        }
        if (minimumPoints != null && points < minimumPoints) {
            return measured(KpiResult.notJudged(kpi, NotJudged.TOO_FEW_POINTS, points + (points == 1 ? " point" : " points")
                    + "; " + MINIMUM_POINTS_PROPERTY + " asks for " + minimumPoints, Double.NaN, instances)
                    .withFigures(figures), kpi, series, window, step);
        }
        Double reduced = reduce(kpi, series, window, step);
        if (reduced == null) {
            KpiResult spacing = sustainedNeedsWholeSpacing(kpi, series, window, step, Double.NaN, instances, points);
            if (spacing != null) {
                return spacing.withFigures(figures);
            }
            return KpiResult.notJudged(kpi, NotJudged.NO_VALUE, "no value: " + kpi.reducer().describe()
                    + " over " + describeWindow(window) + " has nothing to reduce - the series carries no "
                    + "complete window there", Double.NaN, instances).withFigures(figures);
        }
        return judge(kpi, reduced, Double.NaN, instances, points).withFigures(figures);
    }

    /**
     * The instances an assert's across folds: those with a point in the judged window, as Tutorials 11 and 13 say. It
     * counted every instance collected, so an instance seen only in the ramp-up was counted in {@code instances} (the
     * JSON, the Server tab's Instances column and JUnit's {@code instances:} line) though nothing of it was judged (the
     * re-test of 16 Dec 2026, F-021). The page's mirror counts the same, and the server parity vectors hold both.
     */
    static int instancesInWindow(ServerMetricsPayload.SeriesRecord series, long[] window) {
        int n = 0;
        for (ServerMetricsPayload.InstanceRecord instance : series.getInstances()) {
            List<ServerMetricsPayload.Point> points = instance.getPoints();
            if (points == null) {
                continue;
            }
            for (ServerMetricsPayload.Point p : points) {
                if (p.getTs() >= window[0] && p.getTs() <= window[1]) {
                    n++;
                    break;
                }
            }
        }
        return n;
    }

    /** Whether the series came back with points to read: not FAILED, EMPTY or not requested. */
    private static boolean returnedPoints(ServerMetricsPayload.SeriesRecord series) {
        try {
            return series.collectionStatus().judgeable();
        } catch (IllegalArgumentException unknownWireName) {
            return false;
        }
    }

    /** {@code blocked} standing on its series' figures, with the number the series measured (FR-006). */
    private static KpiResult standing(KpiResult blocked, ServerKpi kpi, ServerMetricsPayload.SeriesRecord series,
                                      ServerMetricsPayload payload, long[] window) {
        return measured(blocked.withInstances(instancesInWindow(series, window)).withFigures(figuresOf(series, payload, window)),
                kpi, series, window, stepOf(payload, series.getSource()));
    }

    /**
     * {@code notJudged} with the number its series measured over the judged window (spec 007, FR-006), when the
     * window holds a point and the reduction answers: the same reduction a verdict would take, never a second one.
     */
    private static KpiResult measured(KpiResult notJudged, ServerKpi kpi, ServerMetricsPayload.SeriesRecord series,
                                      long[] window, long step) {
        if (notJudged.pointsJudged() == null || notJudged.pointsJudged() == 0 || kpi.reducer() == null
                || !kpi.reducer().toleranceHasLevel() || !spansWholeSteps(kpi.reducer(), step)) {
            return notJudged;
        }
        Double number = reduce(kpi, series, window, step);
        return number == null || Double.isNaN(number) ? notJudged : notJudged.withMeasured(number);
    }

    /**
     * What a series' points in the judged window stand on (spec 007, FR-004): {@link Coverage#over} on the row's
     * spacing, {@link ServerMetricsPayload.SourceRecord#spacingFor} - the step the tester gave, else the series'
     * own, else the step asked of Prometheus or a recording. Mirrored by report.js's {@code dataFigures}.
     */
    static Coverage.Figures figuresOf(ServerMetricsPayload.SeriesRecord series, ServerMetricsPayload payload,
                                      long[] window) {
        ServerMetricsPayload.SourceRecord source = payload.source(series.getSource());
        List<List<Long>> times = Coverage.timesInside(series.getInstances(), window[0], window[1]);
        long spacing = source == null ? Coverage.spacingFor(null, 0, times) : source.spacingFor(times);
        return Coverage.over(series.getInstances(), window[0], window[1], spacing);
    }

    /**
     * Why {@code figures} fall short of the file's {@code collection.coverageFloor}, or {@code null} when there is
     * no floor or they reach it (spec 007, FR-005). Three sentences, mirrored by report.js's {@code belowTheFloor}:
     * no point at all, a spacing that could not be read, and coverage below the floor with the longest hole.
     */
    static String belowTheFloor(Double floor, Coverage.Figures figures) {
        if (floor == null || floor <= 0) {
            return null;
        }
        String minimum = "the floor " + floorText(floor) + " (collection.coverageFloor)";
        if (figures.points() == 0) {
            return "no point in the judged time: coverage 0% is below " + minimum;
        }
        if (!figures.counted()) {
            return "the spacing of the " + figures.points() + (figures.points() == 1 ? " point" : " points")
                    + " in the judged time could not be read, so coverage cannot be counted against " + minimum
                    + " - give the data's step with wir-collect --step (webinsight.report.servermetrics.step on"
                    + " jmeter -g)";
        }
        if (figures.coverage() >= floor) {
            return null;
        }
        return "coverage " + Coverage.Figures.coverageText(figures.points(), figures.expected())
                + " of the judged time, one point every " + Coverage.Figures.durationText(figures.spacingMillis())
                + ", is below " + minimum + gapText(figures);
    }

    /** A floor as a percent, to two decimals where it has them and none where it does not: 90%, 75.5%. */
    static String floorText(double floor) {
        double percent = Math.round(floor * 10_000) / 100.0;
        return (percent == Math.rint(percent) ? String.valueOf((long) percent) : String.valueOf(percent)) + "%";
    }

    /** The run property a minimum comes from, as the TOO_FEW_POINTS sentence names it (spec 006, C7). */
    public static final String MINIMUM_POINTS_PROPERTY = "webinsight.report.server.minimumpoints";

    /**
     * The only producer of PASS, WARN or FAIL: {@code fail} first, then {@code warn}, on a
     * number the payload actually carried.
     */
    private static KpiResult judge(ServerKpi kpi, double actual, double coverage, int instances, int points) {
        if (kpi.fail() != null && kpi.fail().breaches(actual)) {
            return KpiResult.of(kpi, AssertionStatus.FAIL, actual, kpi.fail(), coverage, instances, points);
        }
        if (kpi.warn() != null && kpi.warn().breaches(actual)) {
            return KpiResult.of(kpi, AssertionStatus.WARN, actual, kpi.warn(), coverage, instances, points);
        }
        return KpiResult.of(kpi, AssertionStatus.PASS, actual, null, coverage, instances, points);
    }

    // ---- the load condition ---------------------------------------------------------

    /**
     * Why the KPI's {@code requiresLoad} stops it, or {@code null} when it has none or it was met. The condition
     * is the client rule {@link LoadCondition#rule()}, judged here by the client judge over the run, so a target
     * and a band mean one thing on both sides.
     */
    private KpiResult loadBlocks(ServerKpi kpi, ReportData run) {
        LoadCondition load = kpi.load();
        if (load == null) {
            return null;
        }
        List<RuleResult> judged = new AssertionEvaluator(words).evaluate(
                Collections.singletonList(load.rule()), run).ruleResults();
        RuleResult result = judged.isEmpty() ? null : judged.get(0);
        if (result == null || result.status() == AssertionStatus.NOT_JUDGED) {
            // The condition decided nothing, so nothing was missed: say it was not judged and why, and never
            // that a load was missed. Not fatal: a renamed load sampler stands the assert down.
            String why = result == null || result.notJudged() == null ? "decided nothing" : result.notJudged().phrase();
            return KpiResult.notJudged(kpi, NotJudged.LOAD_NOT_ACHIEVED, load.field() + " was not judged - it "
                    + why + (result != null && result.notJudgedDetail() != null ? ": " + result.notJudgedDetail() : "")
                    + " - so the load this server assert depends on was never measured");
        }
        if (result.status() == AssertionStatus.FAIL) {
            RuleResult.Match worst = result.worstJudged();
            String unit = load.rule().metric().unit().suffix();
            // The number beside the condition's own band, so it is never written on it: 12.496/s under gte 12.5.
            return KpiResult.notJudged(kpi, NotJudged.LOAD_NOT_ACHIEVED, load.field() + " not met: "
                    + load.rule().metric().canonicalName() + " "
                    + formatValue(worst.actual(), Digits.bands(null, load.band())) + unit
                    + " on " + (AssertionTarget.OVERALL_KEY.equals(worst.samplerName()) ? "the whole run" : worst.samplerName())
                    + ", where it asks for " + load.band().describe(unit));
        }
        return null;
    }

    /**
     * Why a {@code sustainedFor} cannot be answered at this source's resolution, or {@code null}.
     *
     * <p>A window is complete when its data spans {@code d}, and points arrive every {@code step},
     * so a {@code d} that is not a whole number of steps has <em>no</em> complete window anywhere
     * in the series: {@code sustainedFor: "20s"} against a 15s step can never be true, whatever
     * the run did. Left to the reducer that is NO_VALUE — not a config error, so it exits 0 and
     * the KPI silently decides nothing, which is the exact shape this project keeps closing. It
     * is a defect in the file, and the file is where it can be fixed, so it is INVALID_RULE and
     * the sentence names the step.
     *
     * <p>The step is the collection's — {@code wir-collect --step} — and the sentence says so. It
     * used to say "the source's 1s steps", from before C8 took sources out of the file (U8d), which
     * sent a reader looking for a source to edit.
     */
    private static KpiResult sustainedNeedsWholeSteps(ServerKpi kpi, long step) {
        Reducer reducer = kpi.reducer();
        if (spansWholeSteps(reducer, step)) {
            return null;
        }
        long d = reducer.over().sustainedForMillis();
        return KpiResult.notJudged(kpi, NotJudged.INVALID_RULE, "reduce.over sustainedFor "
                + Durations.format(d) + " is not a whole number of the collection's " + Durations.format(step)
                + " steps, so no window can ever span it - use a multiple of "
                + Durations.format(step) + ", or collect with a finer wir-collect --step");
    }

    /**
     * {@link #sustainedNeedsWholeSteps} for the spacing the data actually has, asked only when the
     * reduction found no complete window (research H11). A CSV keeps its own spacing whatever
     * {@code --step} says: 4 s data collected at the default 15 s step passed the step test for a
     * {@code sustainedFor 30s}, and no window could span 30 s of 4 s points - NO_VALUE, a silent
     * nothing beside a chart showing the breach. Asked after the reduction, so no verdict the
     * points could reach is moved; mirrored by report.js's function of the same name.
     */
    private static KpiResult sustainedNeedsWholeSpacing(ServerKpi kpi, ServerMetricsPayload.SeriesRecord series,
                                                        long[] window, long step, double coverage, int instances,
                                                        int points) {
        Reducer reducer = kpi.reducer();
        if (reducer == null || reducer.over() == null || !reducer.over().isSustainedFor()) {
            return null;
        }
        long spacing = measuredSpacing(series, window);
        long d = reducer.over().sustainedForMillis();
        if (spacing <= 0 || spacing == step || d <= spacing || d % spacing == 0) {
            return null;
        }
        return KpiResult.notJudged(kpi, NotJudged.INVALID_RULE, "reduce.over sustainedFor " + Durations.format(d)
                + " is not a whole number of the data's measured " + Durations.format(spacing) + " spacing (collected at --step "
                + Durations.format(step) + "), so no window can ever span it - use a multiple of "
                + Durations.format(spacing) + ", or export the data at the --step it is collected with",
                coverage, instances, points);
    }

    /**
     * The most frequent gap between consecutive points inside the window, over every instance;
     * the smaller on a tie; 0 when no instance has two points there.
     */
    static long measuredSpacing(ServerMetricsPayload.SeriesRecord series, long[] window) {
        Map<Long, Integer> counts = new java.util.TreeMap<>();
        for (ServerMetricsPayload.InstanceRecord inst : series.getInstances()) {
            List<ServerMetricsPayload.Point> points = inWindow(inst.getPoints(), window);
            for (int i = 1; i < points.size(); i++) {
                long gap = points.get(i).getTs() - points.get(i - 1).getTs();
                if (gap > 0) {
                    counts.merge(gap, 1, Integer::sum);
                }
            }
        }
        long best = 0;
        int most = 0;
        for (Map.Entry<Long, Integer> e : counts.entrySet()) {   // ascending, so a tie keeps the smaller
            if (e.getValue() > most) {
                best = e.getKey();
                most = e.getValue();
            }
        }
        return best;
    }

    /**
     * False exactly when {@link #sustainedNeedsWholeSteps} refuses: a {@code sustainedFor} longer
     * than one step that is not a whole number of them. One test for the evaluator and
     * {@link #judgedActual}.
     */
    private static boolean spansWholeSteps(Reducer reducer, long step) {
        if (reducer == null || reducer.over() == null || !reducer.over().isSustainedFor() || step <= 0) {
            return true;
        }
        long d = reducer.over().sustainedForMillis();
        return d <= step || d % step == 0;
    }

    // ---- the window -------------------------------------------------------------------

    /** {@code [start, end]} in epoch millis, after the ramp-up exclusion. */
    static long[] judgedWindow(ServerMetricsConfig config, ServerMetricsPayload.Window window) {
        return judgedWindow(config.excludeRampUp(), window);
    }

    private static long[] judgedWindow(boolean excludeRampUp, ServerMetricsPayload.Window window) {
        if (window == null) {
            return new long[] {Long.MIN_VALUE, Long.MAX_VALUE};
        }
        long start = window.getStart();
        if (excludeRampUp && window.getRampUpEnd() != null && window.getRampUpEnd() > start) {
            start = window.getRampUpEnd();
        }
        return new long[] {start, window.getEnd()};
    }

    /**
     * The largest value any instance of {@code series} reached inside the judged window, over every
     * instance and every point the collector fetched — or {@code null} when no point falls there.
     *
     * <p>For what the page cannot recompute: it carries a capped copy of a big series (twenty
     * instances, points thinned), and Generate from sources seeds a KPI at headroom over the
     * observed maximum. Seeded from the thinned copy, a spike on a dropped instance or a dropped
     * point was not seen, and the seed FAILed on the very run it claims to pass (C-8).
     *
     * <p><b>The contract is the level's maximum, and nothing else.</b> It is
     * {@link #judgedActual} for {@code reduce: max}, {@code across: max} and no tolerance — by
     * construction, not by a second loop — which is exactly what a custom-query seed declares
     * ({@code report.js} {@code seedKpi}, custom branch), so for that seed it is the number this
     * evaluator will compare. It is <em>not</em> the number for any other reducer: a min metric
     * ({@code up}: min, across min) is judged on its lowest instance's minimum, a slope on a rate
     * per minute, {@code last} on each instance's final point. A catalogue metric's number is
     * {@link #judgedActual} over the catalogue's reducer and across, which the payload writer
     * ships beside this as {@code judgedActuals}, one per metric. The page's {@code seedCandidates}
     * once took this as the number for every capped series, catalogue ones included, and its
     * catalogue seed then prefilled from the thinned copy (SF8); it reads {@code judgedMax} for a
     * custom series only now, and {@code judgedActuals} (through {@code observedOfSeries}) for a
     * catalogue metric.
     *
     * @param config the block the KPIs are judged under, for its ramp-up exclusion; null reads as
     *               the default, which excludes it
     */
    /**
     * What an assert over {@code series} stands on (spec 007): the points of the judged window, the spacing they are
     * counted on, the first and last point and the longest hole - the figures every assert on the series carries,
     * whatever it decided. The payload writer ships them on a capped series ({@code judgedFigures}), where the page's
     * thinned copy cannot count them.
     */
    public static Coverage.Figures judgedFigures(ServerMetricsConfig config, ServerMetricsPayload payload,
                                                 ServerMetricsPayload.SeriesRecord series) {
        return figuresOf(series, payload, judgedWindow(config == null || config.excludeRampUp(), payload.getWindow()));
    }

    public static Double judgedMax(ServerMetricsConfig config, ServerMetricsPayload payload,
                                   ServerMetricsPayload.SeriesRecord series) {
        return judgedActual(config, payload, series, Reducer.of(Reducer.Kind.MAX), Across.MAX);
    }

    /**
     * The number this evaluator would compare for an assert over {@code series} that declares
     * {@code reducer} and {@code across} and nothing that changes the number (no
     * {@code divideBy}): the points inside the judged window, every instance and every point the
     * collector fetched, reduced per instance and then folded across them — the very reduction
     * {@link #evaluate} runs, not a second one. {@code null} when it has no number: no point in the
     * window, a reducer with nothing to say on any instance, a tolerance on a reducer that has no
     * level to hold ({@link Reducer#toleranceHasLevel}, refused as INVALID_RULE), or a
     * {@code sustainedFor} that is not a whole number of the collection's steps (INVALID_RULE too).
     *
     * <p>For what the page cannot recompute (SF8). On a capped copy — twenty instances, points
     * thinned — the metric picker, Set thresholds and Generate read a different series from the
     * one the build judges: they showed a peak of 3 where this method says 120, and seeded
     * {@code fail > 4.3}, which FAILs the run it was suggested from. The payload writer ships this
     * on a capped series as {@code judgedActuals}, one number per catalogue metric whose query finds
     * that series, each over that metric's own reducer and across, whether or not an assert names it.
     *
     * <p>The series' collection status is not consulted. It travels beside the number, and the
     * page's recompute of an uncapped series ({@code reduceAcross}) does not consult it either, so
     * the capped and uncapped paths are one function of the data; a LOW_COVERAGE series still has
     * a number here, which the evaluator would not judge.
     *
     * @param config the block the KPIs are judged under, for its ramp-up exclusion; null reads as
     *               the default, which excludes it
     * @param across null reads as the default, {@link Across#defaultValue()}
     */
    public static Double judgedActual(ServerMetricsConfig config, ServerMetricsPayload payload,
                                      ServerMetricsPayload.SeriesRecord series, Reducer reducer, Across across) {
        if (payload == null || series == null || reducer == null || !reducer.toleranceHasLevel()) {
            return null;
        }
        long step = stepOf(payload, series.getSource());
        if (!spansWholeSteps(reducer, step)) {
            return null;
        }
        long[] window = judgedWindow(config == null || config.excludeRampUp(), payload.getWindow());
        Double reduced = reduce(reducer, across == null ? Across.defaultValue() : across, series, window, step);
        return reduced == null || Double.isNaN(reduced) || Double.isInfinite(reduced) ? null : reduced;
    }

    private static String describeWindow(long[] window) {
        return "the judged window [" + window[0] + ", " + window[1] + "]";
    }

    private static long stepOf(ServerMetricsPayload payload, String sourceId) {
        ServerMetricsPayload.SourceRecord source = payload.source(sourceId);
        return source == null ? 0 : Math.max(0, source.getStepMillis());
    }

    // ---- the number -------------------------------------------------------------------

    /**
     * Which of the KPI's instances its number comes from, as indices into the series the
     * payload carries: under {@code across: max} the instance with the highest reduced value,
     * under {@code across: min} the one with the lowest; under {@code across: avg}, where every
     * instance contributes, the highest and the lowest — the two that pull the average
     * furthest. Empty when the KPI reads no series or nothing
     * reduced. Computed by the very reduction {@link #evaluate} uses, over the same window.
     *
     * <p>For whatever has to drop instances for display: the page's payload is capped at a fixed
     * number per series, and a cap that kept the first N in collector order dropped the very
     * instance a FAIL was about whenever it sorted late — the chart beside the verdict then showed
     * nothing over the band. The payload writer keeps these first, then the worst of the rest by
     * {@link #rankedInstances}, as the client side keeps the worst ({@code RuleResult.cappedTo}).
     */
    public List<Integer> decidingInstances(ServerKpi kpi, ServerMetricsConfig config, ServerMetricsPayload payload) {
        if (kpi == null || config == null || payload == null || kpi.reducer() == null) {
            return new ArrayList<>();
        }
        ServerMetricsPayload.SeriesRecord series = payload.findByQuery(kpi.source(), kpi.query(), kpi.gate());
        if (series == null) {
            return new ArrayList<>();
        }
        return decidingIn(series, kpi.reducer(), kpi.across(), judgedWindow(config, payload.getWindow()),
                stepOf(payload, kpi.source()));
    }

    /**
     * Which of {@code series}' instances the number {@link #judgedActual} gives for {@code reducer}
     * and {@code across} comes from — the same selection as the KPI form above, for a catalogue
     * number whether or not an assert names it: a series no assert names, or the other metric of a
     * query two share (F6).
     *
     * <p>The metric picker shows a capped catalogue series' number ({@code judgedActuals}) whether
     * or not an assert names the metric, and draws the series beside it. When the payload writer
     * kept only the instances an assert's verdict came from, a series no assert named was drawn
     * from its first twenty in collector order: "low 0" over a flat line at 1, "peak 120 s" over one
     * that never reached 3. So this answers the question with exactly {@link #judgedActual}'s
     * guards, window and step — a tolerance with no level to hold, a {@code sustainedFor} that is
     * not a whole number of steps, no point in the window: no number, and no deciding instance
     * either. A deciding instance exists exactly when that method has a number, and under
     * {@code across: max} or {@code min} that one instance reduces to it.
     *
     * @param config the block the KPIs are judged under, for its ramp-up exclusion; null reads as
     *               the default, which excludes it
     * @param across null reads as the default, {@link Across#defaultValue()}
     */
    public static List<Integer> decidingInstances(ServerMetricsConfig config, ServerMetricsPayload payload,
                                                  ServerMetricsPayload.SeriesRecord series, Reducer reducer,
                                                  Across across) {
        if (payload == null || series == null || reducer == null || !reducer.toleranceHasLevel()) {
            return new ArrayList<>();
        }
        long step = stepOf(payload, series.getSource());
        if (!spansWholeSteps(reducer, step)) {
            return new ArrayList<>();
        }
        long[] window = judgedWindow(config == null || config.excludeRampUp(), payload.getWindow());
        return decidingIn(series, reducer, across == null ? Across.defaultValue() : across, window, step);
    }

    /**
     * The selection both forms share: per instance the reduction {@link #evaluate} runs, inside
     * {@code window}; then the instance with the highest value, the lowest under
     * {@code across: min}, and both under {@code across: avg}.
     */
    private static List<Integer> decidingIn(ServerMetricsPayload.SeriesRecord series, Reducer reducer, Across across,
                                            long[] window, long step) {
        List<Integer> deciding = new ArrayList<>();
        int high = -1;
        int low = -1;
        double highValue = Double.NaN;
        double lowValue = Double.NaN;
        List<ServerMetricsPayload.InstanceRecord> instances = series.getInstances();
        for (int i = 0; i < instances.size(); i++) {
            List<ServerMetricsPayload.Point> points = inWindow(instances.get(i).getPoints(), window);
            if (points.isEmpty()) {
                continue;
            }
            double value = reduceOne(reducer, points, step);
            if (Double.isNaN(value)) {
                continue;
            }
            if (high < 0 || value > highValue) {
                high = i;
                highValue = value;
            }
            if (low < 0 || value < lowValue) {
                low = i;
                lowValue = value;
            }
        }
        if (high < 0) {
            return deciding;
        }
        if (across == Across.MIN) {
            // The low instance is the one the number came from. Keeping the high one here kept the
            // healthy database on the chart and dropped the one that went down (SF2).
            deciding.add(low);
            return deciding;
        }
        deciding.add(high);
        if (across == Across.AVG && low != high) {
            deciding.add(low);
        }
        return deciding;
    }

    /**
     * Every instance of the KPI's series that reduces to a number, worst first: the highest reduced
     * value first under {@code across: max} and {@code avg}, the lowest under {@code min}; ties in
     * index order. Datadog's top() and bottom() rank by the reduced value; {@code avg} takes their
     * default direction (5.4: it was the distance from the instances' mean, which no tool offers,
     * and under {@code avg} the payload writer keeps both deciding instances first anyway). Computed by the reduction, window and
     * step {@link #decidingInstances} uses, so under {@code max} and {@code min} its first is the
     * deciding instance.
     *
     * <p>For a display cap's free slots, after the deciding instances: filled in collector order,
     * they kept an instance far inside the band and dropped a second one past it (C5, S4's C08:
     * 26 instances, 83.3 over a warn at 80 not drawn, 6 drawn).
     */
    public List<Integer> rankedInstances(ServerKpi kpi, ServerMetricsConfig config, ServerMetricsPayload payload) {
        if (kpi == null || config == null || payload == null || kpi.reducer() == null) {
            return new ArrayList<>();
        }
        ServerMetricsPayload.SeriesRecord series = payload.findByQuery(kpi.source(), kpi.query(), kpi.gate());
        if (series == null) {
            return new ArrayList<>();
        }
        return rankedIn(series, kpi.reducer(), kpi.across(), judgedWindow(config, payload.getWindow()),
                stepOf(payload, kpi.source()));
    }

    /**
     * As above for a reducer and an across that need not belong to a declared KPI, under
     * {@link #decidingInstances(ServerMetricsConfig, ServerMetricsPayload, ServerMetricsPayload.SeriesRecord,
     * Reducer, Across)}'s guards: where that has no deciding instance, this ranks nothing.
     */
    public static List<Integer> rankedInstances(ServerMetricsConfig config, ServerMetricsPayload payload,
                                                ServerMetricsPayload.SeriesRecord series, Reducer reducer,
                                                Across across) {
        if (payload == null || series == null || reducer == null || !reducer.toleranceHasLevel()) {
            return new ArrayList<>();
        }
        long step = stepOf(payload, series.getSource());
        if (!spansWholeSteps(reducer, step)) {
            return new ArrayList<>();
        }
        long[] window = judgedWindow(config == null || config.excludeRampUp(), payload.getWindow());
        return rankedIn(series, reducer, across, window, step);
    }

    private static List<Integer> rankedIn(ServerMetricsPayload.SeriesRecord series, Reducer reducer, Across across,
                                          long[] window, long step) {
        List<Integer> ranked = new ArrayList<>();
        Map<Integer, Double> values = new LinkedHashMap<>();
        List<ServerMetricsPayload.InstanceRecord> instances = series.getInstances();
        for (int i = 0; i < instances.size(); i++) {
            List<ServerMetricsPayload.Point> points = inWindow(instances.get(i).getPoints(), window);
            if (points.isEmpty()) {
                continue;
            }
            double value = reduceOne(reducer, points, step);
            if (!Double.isNaN(value)) {
                ranked.add(i);
                values.put(i, value);
            }
        }
        Across direction = across == null ? Across.defaultValue() : across;
        // A stable sort over ascending indices: ties stay in index order.
        if (direction == Across.MIN) {
            ranked.sort((a, b) -> Double.compare(values.get(a), values.get(b)));
        } else {
            ranked.sort((a, b) -> Double.compare(values.get(b), values.get(a)));
        }
        return ranked;
    }

    /** The reduced value {@link Across} the instances, or {@code null} when nothing could be reduced. */
    static Double reduce(ServerKpi kpi, ServerMetricsPayload.SeriesRecord series, long[] window, long step) {
        return reduce(kpi.reducer(), kpi.across(), series, window, step);
    }

    /**
     * As above, for a reducer and an across that need not belong to a declared KPI — the one
     * reduction {@link #evaluate} and {@link #judgedActual} share.
     */
    private static Double reduce(Reducer reducer, Across across, ServerMetricsPayload.SeriesRecord series,
                                 long[] window, long step) {
        List<Double> perInstance = new ArrayList<>();
        for (ServerMetricsPayload.InstanceRecord inst : series.getInstances()) {
            List<ServerMetricsPayload.Point> points = inWindow(inst.getPoints(), window);
            if (points.isEmpty()) {
                continue;
            }
            double value = reduceOne(reducer, points, step);
            if (!Double.isNaN(value)) {
                perInstance.add(value);
            }
        }
        if (perInstance.isEmpty()) {
            return null;
        }
        if (across == Across.AVG) {
            double sum = 0;
            for (double v : perInstance) {
                sum += v;
            }
            return fifteenDigits(sum / perInstance.size());
        }
        boolean low = across == Across.MIN;
        double worst = low ? Double.POSITIVE_INFINITY : Double.NEGATIVE_INFINITY;
        for (double v : perInstance) {
            worst = low ? Math.min(worst, v) : Math.max(worst, v);
        }
        return worst;
    }

    /**
     * An average to 15 significant digits, before it is judged. A sum in doubles leaves noise in the last digits: 0.05
     * and 0.55 average 0.30000000000000004, which FAILed {@code gt 0.3}, and a WARN read beside a "0.3" the digits rule
     * writes (the re-test of 16 Dec 2026, F-044). Fifteen digits is what a double holds of any decimal number, so the
     * figure is the one the points mean. A tie rounds away from zero, as the page's {@code toPrecision(15)} does.
     */
    public static double fifteenDigits(double v) {
        if (!Double.isFinite(v) || v == 0) {
            return v;
        }
        return new BigDecimal(v).round(new java.math.MathContext(15, java.math.RoundingMode.HALF_UP)).doubleValue();
    }

    private static List<ServerMetricsPayload.Point> inWindow(List<ServerMetricsPayload.Point> points, long[] window) {
        List<ServerMetricsPayload.Point> in = new ArrayList<>(points.size());
        for (ServerMetricsPayload.Point p : points) {
            if (p.getTs() >= window[0] && p.getTs() <= window[1]) {
                in.add(p);
            }
        }
        in.sort((a, b) -> Long.compare(a.getTs(), b.getTs()));
        return in;
    }

    /** One instance's points, already inside the window and ascending, to one number — or NaN. */
    static double reduceOne(Reducer reducer, List<ServerMetricsPayload.Point> points, long step) {
        Reducer.Over over = reducer.over();
        if (over != null) {
            boolean high = reducer.kind() == Reducer.Kind.MAX;
            if (over.isSustainedFor()) {
                return sustained(points, over.sustainedForMillis(), step, high);
            }
            return withinBudget(values(points), over.breachBudget(), high);
        }
        switch (reducer.kind()) {
            case MAX:
                return extreme(points, true);
            case MIN:
                return extreme(points, false);
            case AVG: {
                double sum = 0;
                for (ServerMetricsPayload.Point p : points) {
                    sum += p.getValue();
                }
                return fifteenDigits(sum / points.size());
            }
            case LAST:
                return points.get(points.size() - 1).getValue();
            case PERCENTILE:
                return percentile(values(points), reducer.percentile());
            case SLOPE:
                return slopePerMinute(points);
        }
        throw new IllegalStateException("no reduction for " + reducer.kind() + " - add one");
    }

    private static double extreme(List<ServerMetricsPayload.Point> points, boolean high) {
        double best = high ? Double.NEGATIVE_INFINITY : Double.POSITIVE_INFINITY;
        for (ServerMetricsPayload.Point p : points) {
            best = high ? Math.max(best, p.getValue()) : Math.min(best, p.getValue());
        }
        return best;
    }

    private static List<Double> values(List<ServerMetricsPayload.Point> points) {
        List<Double> values = new ArrayList<>(points.size());
        for (ServerMetricsPayload.Point p : points) {
            values.add(p.getValue());
        }
        return values;
    }

    /** {@code pN}: the point JMeter's Aggregate Report would take, by the rule the response times go by. */
    private static double percentile(List<Double> values, double percentile) {
        return valueAt(values, ResponseTimeDistribution.rank(values.size(), percentile));
    }

    /**
     * A breach budget's level: the {@code floor(budget × n)} worst values are set aside, and this is the worst of
     * the others, so a band is breached only when more than the budget's share of the values breaches it. Counted
     * at {@link #fifteenDigits}, or 0.29 of 100 is 28.999999999999996 and one value too few is set aside (F-705).
     * Not {@link #percentile}, whose rank rounds and may leave out one point more. A budget of 1 leaves no others: the
     * best point is judged, so it fails when every point is in breach.
     */
    static double withinBudget(List<Double> values, double budget, boolean high) {
        long aside = (long) Math.floor(fifteenDigits(budget * values.size()));
        return valueAt(values, high ? values.size() - aside : aside + 1);
    }

    /** The {@code rank}-th smallest value, counted from 1 and clamped to the values there are; NaN when none. */
    private static double valueAt(List<Double> values, long rank) {
        if (values.isEmpty()) {
            return Double.NaN;
        }
        List<Double> sorted = new ArrayList<>(values);
        Collections.sort(sorted);
        return sorted.get((int) Math.max(1, Math.min(sorted.size(), rank)) - 1);
    }

    /**
     * The highest level held for at least {@code d} (or the lowest, for {@code min}): for every
     * point as a window start, the min (max) of the values within {@code [t, t + d]}, counting
     * only windows whose data actually spans {@code d} — the last point in the window is at
     * {@code t + d} or later. NaN when no window is complete.
     *
     * <p>The span test and the value loop must agree on the interval or the last window of a
     * series is judged on fewer points than the rest: allowing the span a free {@code step}
     * accepted a two-sample spike at the tail as "held for 30s", while the identical spike
     * mid-series reduced to the surrounding level.
     */
    static double sustained(List<ServerMetricsPayload.Point> points, long d, long step, boolean high) {
        if (d <= step) {
            return extreme(points, high);
        }
        double best = Double.NaN;
        for (int i = 0; i < points.size(); i++) {
            long start = points.get(i).getTs();
            long end = start + d;
            double level = points.get(i).getValue();
            long last = start;
            for (int j = i; j < points.size() && points.get(j).getTs() <= end; j++) {
                level = high ? Math.min(level, points.get(j).getValue()) : Math.max(level, points.get(j).getValue());
                last = points.get(j).getTs();
            }
            if (last - start < d) {
                continue;   // the window runs past the data: not held for d at this resolution
            }
            if (Double.isNaN(best)) {
                best = level;
            } else {
                best = high ? Math.max(best, level) : Math.min(best, level);
            }
        }
        return best;
    }

    /** Least-squares slope of value against time, in units per minute. NaN below two distinct timestamps. */
    static double slopePerMinute(List<ServerMetricsPayload.Point> points) {
        if (points.size() < 2) {
            return Double.NaN;
        }
        long t0 = points.get(0).getTs();
        double n = points.size();
        double sumX = 0, sumY = 0, sumXY = 0, sumXX = 0;
        for (ServerMetricsPayload.Point p : points) {
            double x = (p.getTs() - t0) / 60_000.0;
            double y = p.getValue();
            sumX += x;
            sumY += y;
            sumXY += x * y;
            sumXX += x * x;
        }
        double denominator = n * sumXX - sumX * sumX;
        if (denominator == 0) {
            return Double.NaN;
        }
        return (n * sumXY - sumX * sumY) / denominator;
    }

    // ---- the collection step's detail ---------------------------------------------------

    /**
     * {@code "; no point between <from> and <to> (<n> s)"}: the figures' longest hole (spec 007, FR-004), in
     * ISO-8601 UTC to the second, or "" when there is none. The page's {@code gapText} writes the same words.
     */
    static String gapText(Coverage.Figures figures) {
        String gap = figures.gapText();
        return gap == null ? "" : "; " + gap;
    }

    private static String collectionDetail(CollectionStatus status, ServerMetricsPayload.SeriesRecord series,
                                           ServerMetricsConfig config, ServerMetricsPayload payload) {
        switch (status) {
            case FAILED: {
                if (series.getError() != null) {
                    return series.getError();
                }
                ServerMetricsPayload.SourceRecord source = payload.source(series.getSource());
                // Not "the source never answered" (SF23): a series fails on its own - one bad CSV
                // row, one query a source refused - while the source answers every other series
                // and reads PARTIAL. Without an error on either, all that is known is the status.
                return source != null && source.getError() != null ? source.getError()
                        : "the payload marks it FAILED and records no reason";
            }
            case EMPTY: {
                // A CSV is searched by component and metric, never by a query: "the query matched no
                // series" sent its reader looking for PromQL the file never held. The page's
                // collectionDetail says the same words.
                ServerMetricsPayload.SourceRecord source = payload.source(series.getSource());
                if (source != null && "csv".equals(source.getType()) && series.getComponent() != null) {
                    return "no row of the CSV names component " + series.getComponent() + ", metric "
                            + (series.getMetric() != null ? series.getMetric() : series.getResolvedQuery());
                }
                return "the query matched no series";
            }
            case NOT_REQUESTED:
                return "no series was collected for this server assert - re-run wir-collect";
            case OK:
            case PARTIAL:
            case INSUFFICIENT:   // an older payload's: judged by the floor at judging (spec 007, FR-002)
                return null;
        }
        return null;
    }

    /**
     * A client load rule's measured value, as the LOAD_NOT_ACHIEVED sentence quotes it beside the
     * band it breached: the number and the spelling of {@code JunitXmlWriter.formatValue}, which
     * prints the same actual in the same artifact set. {@code String.format("%.2f")} alone quoted a
     * FAIL at 12.496 req/s under {@code lt 12.5} as "throughput 12.50/s breached &lt; 12.5 /s", on
     * the band it had FAILed, while the CI/CD JSON's {@code assertions[]} wrote the rule's actual
     * with the digits that keep it off it (Q19).
     *
     * <ul>
     *   <li>A whole number is written as it is.</li>
     *   <li>Anything else is {@link Digits#beside} at two decimals over every band the load rule
     *       declares and a band of 0 (never zero), so the number is round2's at a decimal tie
     *       (1.005 is "1.00", where {@code %.2f} wrote "1.01") and 0.004 is not "0.00".</li>
     *   <li>Spelled {@code %.2f} when that number has at most two decimals (12.50 keeps its zero),
     *       and otherwise with every digit it has (12.496), never in E notation.</li>
     * </ul>
     *
     * <p>{@code WIR.serverKpis}' {@code javaMeasured} in report.js is the mirror, word for word: the
     * sentence is the CI/CD JSON's {@code reason} and the board's. The server parity vectors pin
     * the two together.
     */
    private static String formatValue(double value, double... bands) {
        if (Double.isNaN(value)) {
            return "-";
        }
        if (value == Math.rint(value) && Math.abs(value) < 1e15) {
            return String.valueOf((long) value);
        }
        if (Double.isInfinite(value)) {
            return String.format(Locale.US, "%.2f", value);
        }
        double n = Digits.beside(value, 2, Digits.withZero(bands));
        BigDecimal digits = BigDecimal.valueOf(n).stripTrailingZeros();
        return digits.scale() <= 2 ? String.format(Locale.US, "%.2f", n) : digits.toPlainString();
    }
}
