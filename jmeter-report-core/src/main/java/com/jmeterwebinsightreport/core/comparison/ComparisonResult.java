package com.jmeterwebinsightreport.core.comparison;

import com.jmeterwebinsightreport.core.model.OverallMetrics;
import com.jmeterwebinsightreport.core.model.ReportData;
import com.jmeterwebinsightreport.core.model.SamplerStatistics;

import java.util.*;

/**
 * Holds comparison data between a baseline and current test run.
 * Computes per-sampler deltas and flags regressions.
 *
 * <p>A pair of one tool (JMeter against JMeter, k6 against k6) is judged by the thresholds. A pair of two tools
 * (JMeter against k6) is compared without judging (spec 004, FR-004): the two tools time a request differently, so
 * their numbers are two readings, and no row, the whole run included, is flagged.
 */
public class ComparisonResult {

    private final ReportData baseline;
    private final ReportData current;
    private final List<SamplerDiff> samplerDiffs;
    private final SamplerDiff wholeRunDiff;
    private final ComparisonThresholds thresholds;
    /** Whether both runs were recorded by one tool: only then is a change judged. */
    private final boolean sameTool;

    public ComparisonResult(ReportData baseline, ReportData current) {
        this(baseline, current, new ComparisonThresholds());
    }

    public ComparisonResult(ReportData baseline, ReportData current, ComparisonThresholds thresholds) {
        this.baseline = baseline;
        this.current = current;
        this.thresholds = thresholds != null ? thresholds : new ComparisonThresholds();
        this.sameTool = toolKey(toolOf(baseline)).equals(toolKey(toolOf(current)));
        this.samplerDiffs = computeDiffs();
        // The two runs' whole runs, compared as every row is compared: a JMeter user reads two
        // Aggregate Reports' TOTAL rows side by side, and those are counted per sample over each run,
        // never added up from the rows (plan v2 item 3). Each is OverallMetrics, the one definition of
        // the run as a whole that the run's own tiles, Sigma Total row, CI/CD JSON and asserts read, so
        // the comparison's figures are the ones each run's own page shows.
        this.wholeRunDiff = new SamplerDiff(WHOLE_RUN, wholeRunOf(baseline), wholeRunOf(current), this.thresholds,
                sameTool);
    }

    /** The tool that recorded a run: null for JMeter, whose runs name none. */
    private static String toolOf(ReportData data) {
        return data == null || data.getMetadata() == null ? null : data.getMetadata().getToolName();
    }

    /** A tool's name as one key: JMeter for none, and case does not matter (as the page's words table reads it). */
    private static String toolKey(String tool) {
        return tool == null || tool.trim().isEmpty() ? "jmeter" : tool.trim().toLowerCase(Locale.ROOT);
    }

    /** A run's whole run (OverallMetrics) as the statistics a compared row is made of. */
    static SamplerStatistics wholeRunOf(ReportData data) {
        OverallMetrics m = OverallMetrics.of(data);
        SamplerStatistics s = new SamplerStatistics();
        s.setSamplerName(WHOLE_RUN);
        s.setSampleCount(m.getTotalSamples());
        s.setErrorCount(m.getTotalErrors());
        s.setErrorRate(m.getErrorRate());
        s.setMeanResponseTime(m.getMean());
        s.setMedianResponseTime(m.getMedian());
        s.setPercentile90(m.getP90());
        s.setPercentile95(m.getP95());
        s.setPercentile99(m.getP99());
        s.setMinResponseTime(m.getMin());
        s.setMaxResponseTime(m.getMax());
        s.setThroughput(m.getThroughput());
        s.setReceivedBytesPerSec(m.getReceivedBytesPerSec());
        s.setSentBytesPerSec(m.getSentBytesPerSec());
        return s;
    }

    /** What the whole-run comparison is called, as the CI/CD JSON calls the whole run. */
    public static final String WHOLE_RUN = "Whole run";

    /** The five figures a threshold judges, as the page's rows name them ({@link SamplerDiff#getCrossed}). */
    public static final String ERROR_RATE = "errorRate";
    public static final String MEAN = "mean";
    public static final String P95 = "p95";
    public static final String P99 = "p99";
    public static final String THROUGHPUT = "throughput";

    public ReportData getBaseline() { return baseline; }
    public ReportData getCurrent() { return current; }
    public List<SamplerDiff> getSamplerDiffs() { return samplerDiffs; }
    /** The baseline's whole run against this run's (each its OverallMetrics), judged by the same
     *  thresholds as every row. */
    public SamplerDiff getWholeRunDiff() { return wholeRunDiff; }
    public ComparisonThresholds getThresholds() { return thresholds; }
    /** Whether both runs were recorded by one tool: a pair of two tools is compared without judging (spec 004). */
    public boolean isSameTool() { return sameTool; }
    /** The tool that recorded the baseline: null for JMeter. */
    public String getBaselineTool() { return toolOf(baseline); }
    /** The tool that recorded this run: null for JMeter. */
    public String getCurrentTool() { return toolOf(current); }

    public boolean hasRegressions() {
        return samplerDiffs.stream().anyMatch(SamplerDiff::isRegression);
    }

    private List<SamplerDiff> computeDiffs() {
        Map<String, SamplerStatistics> baseMap = new LinkedHashMap<>();
        if (baseline.getSamplerStatistics() != null) {
            for (SamplerStatistics s : baseline.getSamplerStatistics()) {
                baseMap.put(s.getSamplerName(), s);
            }
        }

        List<SamplerDiff> diffs = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        if (current.getSamplerStatistics() != null) {
            for (SamplerStatistics curr : current.getSamplerStatistics()) {
                SamplerStatistics base = baseMap.get(curr.getSamplerName());
                diffs.add(new SamplerDiff(curr.getSamplerName(), base, curr, thresholds, sameTool));
                seen.add(curr.getSamplerName());
            }
        }

        // Samplers present in the baseline but absent from the current run. Iterating only
        // over `current` dropped them entirely: a sampler whose requests all failed to
        // dispatch simply disappeared, with no diff, no flag, and no way for
        // hasRegressions() to notice that a whole endpoint stopped being exercised.
        for (Map.Entry<String, SamplerStatistics> entry : baseMap.entrySet()) {
            if (!seen.contains(entry.getKey())) {
                diffs.add(new SamplerDiff(entry.getKey(), entry.getValue(), null, thresholds, sameTool));
            }
        }
        return diffs;
    }

    /**
     * Per-sampler comparison showing deltas between baseline and current.
     */
    public static class SamplerDiff {
        private final String samplerName;
        private final SamplerStatistics baseline;
        private final SamplerStatistics current;

        // Computed deltas (current - baseline), null if no baseline
        private final Double deltaMean;
        private final Double deltaP95;
        private final Double deltaP99;
        private final Double deltaErrorRate;
        private final Double deltaThroughput;
        private final boolean regression;
        /** What the thresholds are held against; empty without a baseline or a current run. */
        private final Map<String, Double> changes;
        /** The figures that crossed their threshold: what made a regression one. */
        private final List<String> crossed;
        private final boolean isNew;
        /** Present in the baseline but gone from the current run. */
        private final boolean removed;

        public SamplerDiff(String samplerName, SamplerStatistics baseline, SamplerStatistics current,
                           ComparisonThresholds thresholds) {
            this(samplerName, baseline, current, thresholds, true);
        }

        /** {@code judged} false: a row of a pair of two tools, never a regression (spec 004, FR-004). */
        public SamplerDiff(String samplerName, SamplerStatistics baseline, SamplerStatistics current,
                           ComparisonThresholds thresholds, boolean judged) {
            this.samplerName = samplerName;
            this.baseline = baseline;
            this.current = current;
            this.isNew = (baseline == null);
            this.removed = (current == null);

            if (baseline != null && current != null) {
                this.deltaMean = current.getMeanResponseTime() - baseline.getMeanResponseTime();
                this.deltaP95 = current.getPercentile95() - baseline.getPercentile95();
                this.deltaP99 = current.getPercentile99() - baseline.getPercentile99();
                this.deltaErrorRate = current.getErrorRate() - baseline.getErrorRate();
                this.deltaThroughput = current.getThroughput() - baseline.getThroughput();

                this.changes = new LinkedHashMap<>();
                changes.put(P95, percentOf(baseline.getPercentile95(), deltaP95));
                changes.put(ERROR_RATE, deltaErrorRate);
                changes.put(MEAN, percentOf(baseline.getMeanResponseTime(), deltaMean));
                changes.put(P99, percentOf(baseline.getPercentile99(), deltaP99));
                changes.put(THROUGHPUT, percentOf(baseline.getThroughput(), deltaThroughput));

                // Check each enabled threshold for regression
                Map<String, Double> limits = new HashMap<>();
                limits.put(P95, thresholds.getP95PctChangeThreshold());
                limits.put(ERROR_RATE, thresholds.getErrorRateChangeThreshold());
                limits.put(MEAN, thresholds.getMeanPctChangeThreshold());
                limits.put(P99, thresholds.getP99PctChangeThreshold());
                limits.put(THROUGHPUT, thresholds.getThroughputPctChangeThreshold());
                List<String> over = new ArrayList<>();
                changes.forEach((figure, change) -> {
                    double worse = THROUGHPUT.equals(figure) ? -change : change;
                    if (thresholds.isEnabled(limits.get(figure)) && worse > limits.get(figure)) over.add(figure);
                });
                this.crossed = judged ? over : new ArrayList<>();
                this.regression = !this.crossed.isEmpty();
            } else {
                // New (no baseline) or removed (no current): no deltas to compute. A removed
                // sampler counts as a regression — an endpoint that stopped being exercised
                // at all is precisely the kind of change a pipeline gate should catch.
                this.deltaMean = null;
                this.deltaP95 = null;
                this.deltaP99 = null;
                this.deltaErrorRate = null;
                this.deltaThroughput = null;
                this.changes = Collections.emptyMap();
                this.crossed = new ArrayList<>();
                this.regression = judged && (current == null);
            }
        }

        /** The change in percent of the baseline; from a baseline of 0, any increase is +100%. */
        private static double percentOf(double baseline, double delta) {
            return baseline > 0 ? (delta / baseline) * 100.0 : (delta > 0 ? 100.0 : 0);
        }

        public String getSamplerName() { return samplerName; }
        public SamplerStatistics getBaseline() { return baseline; }
        public SamplerStatistics getCurrent() { return current; }
        public Double getDeltaMean() { return deltaMean; }
        public Double getDeltaP95() { return deltaP95; }
        public Double getDeltaP99() { return deltaP99; }
        public Double getDeltaErrorRate() { return deltaErrorRate; }
        public Double getDeltaThroughput() { return deltaThroughput; }
        public boolean isRegression() { return regression; }
        /** The figures that crossed their threshold ({@link #ERROR_RATE} and the four beside it): empty for a row that
         *  is no regression, and for a removed sampler, which is one without a figure. */
        public List<String> getCrossed() { return Collections.unmodifiableList(crossed); }
        /**
         * The change of each judged figure ({@link #ERROR_RATE} and the four beside it), not rounded: the error rate in
         * points, the others in percent of the baseline, a fall below 0. The Compare tab judges by these when the
         * reader sets other thresholds, and by the rounded figures it shows a limit of 2 was not crossed by 2.004.
         */
        public Map<String, Double> getChanges() { return Collections.unmodifiableMap(changes); }
        public boolean isNew() { return isNew; }
        public boolean isRemoved() { return removed; }

        /**
         * Get percentage change for a delta. Positive = worse (for response times).
         */
        // The deltas are null for BOTH a new sampler (no baseline) and a removed one (no
        // current), so these must guard on the delta itself — checking only `baseline` let a
        // removed sampler through and unboxed a null Double.
        public double getP95PctChange() {
            if (deltaP95 == null || baseline == null || baseline.getPercentile95() == 0) return 0;
            return (deltaP95 / baseline.getPercentile95()) * 100.0;
        }

        public double getMeanPctChange() {
            if (deltaMean == null || baseline == null || baseline.getMeanResponseTime() == 0) return 0;
            return (deltaMean / baseline.getMeanResponseTime()) * 100.0;
        }
    }
}
