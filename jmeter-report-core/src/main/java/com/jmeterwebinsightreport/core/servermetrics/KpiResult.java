package com.jmeterwebinsightreport.core.servermetrics;

import com.jmeterwebinsightreport.core.assertion.AssertionStatus;
import com.jmeterwebinsightreport.core.assertion.Judged;
import com.jmeterwebinsightreport.core.assertion.JudgedResult;
import com.jmeterwebinsightreport.core.assertion.NotJudged;
import com.jmeterwebinsightreport.core.assertion.Predicate;
import com.jmeterwebinsightreport.core.servermetrics.collect.Coverage;
import com.jmeterwebinsightreport.core.servermetrics.collect.ServerMetricsPayload;

/**
 * What one KPI decided, and against what.
 *
 * <p>The server-side {@code RuleResult}. There are no matches: a KPI judges one number, the
 * reduced series folded {@link Across} its instances. The per-instance values are display data
 * (charted, "and N more") and travel in the payload beside the series, never here — which is
 * what keeps pod names out of every per-sampler output.
 *
 * <p>The factories are <em>public</em>, unlike {@code RuleResult}'s, so that M4's report-module
 * tests can build a {@code SOURCE_FAILED} result without an evaluator and prove the JUnit
 * writer renders it as a {@code <failure>} (the writer does not read {@code KpiResult}s yet —
 * M4). The client kept its factories package-private because the engine was the only producer;
 * here M3's collection status will be a second one.
 */
public final class KpiResult implements JudgedResult {

    private final ServerKpi kpi;
    private final AssertionStatus status;
    private final double actual;
    private final Predicate breached;
    private final NotJudged notJudged;
    private final String notJudgedDetail;
    private final double coverage;
    private final int instances;
    private final Integer pointsJudged;
    private final Coverage.Figures figures;
    private final String decidedBy;
    private ServerMetricsPayload.ReadAs readAs;

    private KpiResult(ServerKpi kpi, AssertionStatus status, double actual, Predicate breached,
                      NotJudged notJudged, String notJudgedDetail, double coverage, int instances,
                      Integer pointsJudged) {
        this(kpi, status, actual, breached, notJudged, notJudgedDetail, coverage, instances, pointsJudged, null);
    }

    private KpiResult(ServerKpi kpi, AssertionStatus status, double actual, Predicate breached,
                      NotJudged notJudged, String notJudgedDetail, double coverage, int instances,
                      Integer pointsJudged, Coverage.Figures figures) {
        this(kpi, status, actual, breached, notJudged, notJudgedDetail, coverage, instances, pointsJudged, figures, null);
    }

    private KpiResult(ServerKpi kpi, AssertionStatus status, double actual, Predicate breached,
                      NotJudged notJudged, String notJudgedDetail, double coverage, int instances,
                      Integer pointsJudged, Coverage.Figures figures, String decidedBy) {
        this.decidedBy = decidedBy;
        this.kpi = kpi;
        this.status = status;
        this.actual = actual;
        this.breached = breached;
        this.notJudged = notJudged;
        this.notJudgedDetail = notJudgedDetail;
        this.coverage = coverage;
        this.instances = instances;
        this.pointsJudged = pointsJudged;
        this.figures = figures;
    }

    /**
     * This result standing on {@code figures} (spec 007, FR-004): its points, coverage and the rest are theirs, so
     * every surface reads one count. The verdict, the number and the reason are unchanged.
     */
    public KpiResult withFigures(Coverage.Figures figures) {
        if (figures == null) {
            return this;
        }
        return new KpiResult(kpi, status, actual, breached, notJudged, notJudgedDetail, figures.coverage(), instances,
                figures.points(), figures, decidedBy);
    }

    /** This result over a series read under another tool's name ({@link #readAs()}): the evaluator's last step. */
    KpiResult withReadAs(ServerMetricsPayload.ReadAs readAs) {
        KpiResult copy = new KpiResult(kpi, status, actual, breached, notJudged, notJudgedDetail, coverage, instances,
                pointsJudged, figures, decidedBy);
        copy.readAs = readAs;
        return copy;
    }

    /**
     * This result over a series of {@code instances} instances: a result the load blocked before its series was read
     * still says how many instances its number and figures come from (spec 007), as every other result does.
     */
    KpiResult withInstances(int instances) {
        return new KpiResult(kpi, status, actual, breached, notJudged, notJudgedDetail, coverage, instances,
                pointsJudged, figures, decidedBy);
    }

    /**
     * This NO DATA result read through its assert's {@code whenNoData} (spec 009): a PASS or a FAIL with no number and
     * no band, standing on the figures the series had, whose {@link #decidedBy()} says so - {@code no data, read as
     * PASS (whenNoData: pass): <the no-data sentence>}. Any other result, and an assert that keeps the default, is
     * returned as it is: an error, a skip and a disabled assert are never read as no data.
     */
    public KpiResult readThroughWhenNoData() {
        WhenNoData when = kpi.whenNoData();
        if (status != AssertionStatus.NOT_JUDGED || notJudged == null
                || notJudged.group() != NotJudged.Group.NO_DATA || when == null || when == WhenNoData.NOT_JUDGED) {
            return this;
        }
        AssertionStatus verdict = when == WhenNoData.PASS ? AssertionStatus.PASS : AssertionStatus.FAIL;
        String said = notJudgedDetail != null ? notJudgedDetail : notJudged.phrase();
        return new KpiResult(kpi, verdict, Double.NaN, null, null, null, coverage, instances, pointsJudged, figures,
                "no data, read as " + verdict.name() + " (whenNoData: " + when.key() + "): " + said);
    }

    /**
     * A not-judged result carrying the number its series measured (spec 007, FR-006): under TOO_FEW_POINTS,
     * LOW_COVERAGE and LOAD_NOT_ACHIEVED a reader still sees what the data said. It decides nothing: the status,
     * the reason and {@link #breachedBand()} stay as they were, so a number is never read as a verdict.
     */
    public KpiResult withMeasured(double measured) {
        if (status != AssertionStatus.NOT_JUDGED) {
            throw new IllegalStateException("only a not-judged result carries a measured number: " + this);
        }
        return new KpiResult(kpi, status, measured, null, notJudged, notJudgedDetail, coverage, instances,
                pointsJudged, figures);
    }

    /** A KPI that decided something: PASS, WARN or FAIL on {@code actual}. */
    public static KpiResult of(ServerKpi kpi, AssertionStatus status, double actual,
                               Predicate breached, double coverage, int instances) {
        return of(kpi, status, actual, breached, coverage, instances, null);
    }

    /** As above, judged on {@code pointsJudged} step slots of the judged window (spec 006, C7). */
    public static KpiResult of(ServerKpi kpi, AssertionStatus status, double actual,
                               Predicate breached, double coverage, int instances, Integer pointsJudged) {
        if (status == null || !status.gates()) {
            throw new IllegalArgumentException("a judged result needs a gating status, not " + status);
        }
        return new KpiResult(kpi, status, actual, breached, null, null, coverage, instances, pointsJudged);
    }

    /** A KPI that decided nothing, and why. {@code detail} may be null where the phrase suffices. */
    public static KpiResult notJudged(ServerKpi kpi, NotJudged reason, String detail) {
        if (reason == null) {
            throw new IllegalArgumentException("a not-judged result needs its reason");
        }
        return new KpiResult(kpi, AssertionStatus.NOT_JUDGED, Double.NaN, null, reason, detail,
                Double.NaN, 0, null);
    }

    public static KpiResult notJudged(ServerKpi kpi, NotJudged reason) {
        return notJudged(kpi, reason, null);
    }

    /** A not-judged result that still knows how much data arrived — LOW_COVERAGE carries its figure. */
    public static KpiResult notJudged(ServerKpi kpi, NotJudged reason, String detail, double coverage,
                                      int instances) {
        return notJudged(kpi, reason, detail, coverage, instances, null);
    }

    /**
     * As above, once the series reached its points: NO_VALUE, a spacing no window can span, and
     * TOO_FEW_POINTS know how many step slots the judged window held (spec 006, C7).
     */
    public static KpiResult notJudged(ServerKpi kpi, NotJudged reason, String detail, double coverage,
                                      int instances, Integer pointsJudged) {
        if (reason == null) {
            throw new IllegalArgumentException("a not-judged result needs its reason");
        }
        return new KpiResult(kpi, AssertionStatus.NOT_JUDGED, Double.NaN, null, reason, detail,
                coverage, instances, pointsJudged);
    }

    public ServerKpi kpi() { return kpi; }

    @Override public Judged judged() { return kpi; }
    @Override public AssertionStatus status() { return status; }
    @Override public NotJudged notJudged() { return notJudged; }
    @Override public String notJudgedDetail() { return notJudgedDetail; }

    /**
     * The reduced value the bands saw; on a not-judged result, what the series measured where one was taken
     * ({@link #withMeasured}), else {@link Double#NaN}. A number is not a verdict: read {@link #status()}.
     */
    public double actual() { return actual; }

    /** The band that fired, or {@code null} when the KPI passed or was not judged. */
    public Predicate breachedBand() { return breached; }

    /**
     * The share of the judged time's grid that holds a point (spec 007, FR-004: {@link Coverage.Figures#coverage}),
     * 0 with no point, NaN when the spacing could not be read or nothing was looked at.
     */
    public double coverage() { return coverage; }

    /** How many instances the series had before {@link Across} folded them. */
    public int instances() { return instances; }

    /**
     * The points the judged time holds, counted on the data's own grid (spec 007, FR-004: two instances at one
     * grid time count once). {@code null} when the assert was decided before its series was looked at (DISABLED,
     * a refusal, no series, the series' collection status).
     */
    public Integer pointsJudged() { return pointsJudged; }

    /** What the result stands on (spec 007, FR-004), or {@code null} where {@link #pointsJudged()} is. */
    public Coverage.Figures figures() { return figures; }

    /**
     * Where a verdict came from when its assert's {@code whenNoData} gave it (spec 009): one sentence, the page's reason
     * line and JUnit's. {@code null} on every other result.
     */
    public String decidedBy() { return decidedBy; }

    /**
     * The name and kind of number another tool's export gave the series ({@code wir-collect --from}), or {@code null}
     * for a series read by the assert's own query: the number then did not come from {@link ServerKpi#query()} (F-700).
     */
    public ServerMetricsPayload.ReadAs readAs() { return readAs; }

    @Override
    public String toString() {
        return kpi.id() + " " + status + (notJudged != null ? " / " + notJudged : " = " + actual);
    }
}
