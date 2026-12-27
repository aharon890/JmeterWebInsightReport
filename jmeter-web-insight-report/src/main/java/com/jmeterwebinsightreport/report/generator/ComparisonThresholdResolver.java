package com.jmeterwebinsightreport.report.generator;

import com.jmeterwebinsightreport.core.comparison.ComparisonThresholds;
import com.jmeterwebinsightreport.report.annotation.ReportAnnotations;

import java.util.function.Consumer;
import java.util.function.DoubleConsumer;
import java.util.function.Function;

/**
 * Builds {@link ComparisonThresholds} from annotations JSON and/or JMeter -J properties.
 * Precedence, lowest first: defaults, {@code report-annotations.json}, {@code -J} properties.
 *
 * <p>The property lookup arrives as a function rather than a static call to
 * {@code JMeterUtils.getProperty} so this is reachable without standing up JMeter. That is
 * the whole reason it is a class of its own: while the layering lived in a private method
 * of the generator, nothing could test it, and nothing did — the five documented
 * {@code webinsight.compare.*} properties could be deleted outright with every suite green.
 */
final class ComparisonThresholdResolver {

    static final String P95_PROPERTY = "webinsight.compare.p95.threshold";
    static final String ERROR_RATE_PROPERTY = "webinsight.compare.errorrate.threshold";
    static final String MEAN_PROPERTY = "webinsight.compare.mean.threshold";
    static final String P99_PROPERTY = "webinsight.compare.p99.threshold";
    static final String THROUGHPUT_PROPERTY = "webinsight.compare.throughput.threshold";

    private ComparisonThresholdResolver() {}

    static ComparisonThresholds resolve(ReportAnnotations annotations,
                                        Function<String, String> lookup, Consumer<String> ignored) {
        ComparisonThresholds t = new ComparisonThresholds(); // defaults: p95>10%, errorRate>2%

        // Layer 1: from annotations JSON
        if (annotations != null && annotations.getComparisonThresholds() != null) {
            ReportAnnotations.ComparisonThresholdConfig c = annotations.getComparisonThresholds();
            if (c.getP95PctChange() != null) t.setP95PctChangeThreshold(c.getP95PctChange());
            if (c.getErrorRateChange() != null) t.setErrorRateChangeThreshold(c.getErrorRateChange());
            if (c.getMeanPctChange() != null) t.setMeanPctChangeThreshold(c.getMeanPctChange());
            if (c.getP99PctChange() != null) t.setP99PctChangeThreshold(c.getP99PctChange());
            if (c.getThroughputPctChange() != null) t.setThroughputPctChangeThreshold(c.getThroughputPctChange());
        }

        // Layer 2: JMeter -J properties override, one at a time.
        //
        // All five reads used to share a single try/catch, so the FIRST malformed value
        // abandoned every property after it: -Jwebinsight.compare.p95.threshold=abc silently
        // dropped mean, p99 and throughput as well, and the operator was told nothing.
        apply(lookup, P95_PROPERTY, t::setP95PctChangeThreshold, ignored);
        apply(lookup, ERROR_RATE_PROPERTY, t::setErrorRateChangeThreshold, ignored);
        apply(lookup, MEAN_PROPERTY, t::setMeanPctChangeThreshold, ignored);
        apply(lookup, P99_PROPERTY, t::setP99PctChangeThreshold, ignored);
        apply(lookup, THROUGHPUT_PROPERTY, t::setThroughputPctChangeThreshold, ignored);

        return t;
    }

    /**
     * Apply one property if it is set and parses to a finite number. An unset, empty,
     * unparseable or non-finite value leaves whatever the annotations or the defaults already
     * put there, and a value that is not used is said to {@code ignored}.
     *
     * <p>Non-finite is refused as malformed (L5): {@code Double.parseDouble} reads "Infinity",
     * "-Infinity" and "NaN" as text and overflows "1e400" to Infinity, and a threshold of any of
     * them flags nothing whatever the two runs did — a comparison asked for and never made.
     */
    private static void apply(Function<String, String> lookup, String property, DoubleConsumer setter,
                              Consumer<String> ignored) {
        String raw;
        try {
            raw = lookup.apply(property);
        } catch (RuntimeException e) {
            // JMeterUtils may not be available (standalone mode). Not worth a warning per
            // property — it is the same answer five times — and the report is still valid.
            return;
        }
        if (raw == null || raw.trim().isEmpty()) {
            return;
        }
        double value;
        try {
            value = Double.parseDouble(raw.trim());
        } catch (NumberFormatException e) {
            ignored.accept("Ignoring invalid " + property + " '" + raw + "' — keeping the configured or default"
                    + " threshold");
            return;
        }
        if (!Double.isFinite(value)) {
            ignored.accept("Ignoring invalid " + property + " '" + raw + "': it is not a finite number — keeping"
                    + " the configured or default threshold");
            return;
        }
        setter.accept(value);
    }
}
