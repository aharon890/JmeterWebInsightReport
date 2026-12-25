package com.jmeterwebinsightreport.core.model;

import com.jmeterwebinsightreport.core.util.FormatUtil;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * The two limits an Apdex score is counted against, in ms, as JMeter's HTML report has them: a success is satisfied up
 * to T, the toleration threshold, and tolerating up to F, the frustration threshold, both inclusive.
 *
 * <p>They are two settings of JMeter's, not one: F is not 4 x T, the rule of the Apdex standard, because JMeter's
 * report stops at its own F (1500 by default, where 4 x T is 2000), and the two reports of one run would give two scores.
 *
 * <p>{@link #of} is the one rule that reads them, whichever way a report is made: the listener, {@code jmeter -g},
 * {@code build-report} and the listener panel's Rebuild button.
 */
public final class ApdexThresholds {

    /** T for this report alone, over JMeter's. */
    public static final String PROPERTY = "webinsight.apdex.threshold";
    /** JMeter's own properties, which its HTML report reads; JMeter ships both set in {@code jmeter.properties}. */
    public static final String JMETER_SATISFIED = "jmeter.reportgenerator.apdex_satisfied_threshold";
    public static final String JMETER_TOLERATED = "jmeter.reportgenerator.apdex_tolerated_threshold";

    /** JMeter's defaults, 500 and 1500 ms. */
    public static final ApdexThresholds DEFAULT = new ApdexThresholds(500, 1500);

    private final double satisfied;
    private final double tolerated;

    /**
     * @param satisfied T, ms, above 0
     * @param tolerated F, ms, not below T
     */
    public ApdexThresholds(double satisfied, double tolerated) {
        if (!usable(satisfied) || !usable(tolerated) || satisfied > tolerated) {
            throw new IllegalArgumentException("Apdex thresholds are above 0 and T is not above F: T " + satisfied
                    + ", F " + tolerated);
        }
        this.satisfied = satisfied;
        this.tolerated = tolerated;
    }

    /** T: a success at or under it is satisfied. */
    public double satisfied() {
        return satisfied;
    }

    /** F: a success over T and at or under it is tolerating; over it, frustrated. */
    public double tolerated() {
        return tolerated;
    }

    /**
     * The thresholds these properties ask for. T is {@link #PROPERTY}, else JMeter's; F is JMeter's.
     *
     * <p>A value that cannot be used (no number, or not above 0) is said to {@code warn} and the next one in line takes
     * its place: JMeter's T for {@link #PROPERTY}, JMeter's default for JMeter's own. A T above F leaves no tolerating
     * band, so it cannot be used either: {@link #PROPERTY} gives way to JMeter's pair, and JMeter's own pair to its
     * defaults. Every warning names the setting, and what the Apdex uses instead.
     */
    public static ApdexThresholds of(Function<String, String> properties, Consumer<String> warn) {
        List<String> problems = new ArrayList<>();
        Double givenT = number(properties, JMETER_SATISFIED, problems);
        Double givenF = number(properties, JMETER_TOLERATED, problems);
        double t = givenT != null ? givenT : DEFAULT.satisfied;
        double f = givenF != null ? givenF : DEFAULT.tolerated;
        if (t > f) {
            problems.add(JMETER_SATISFIED + "=" + ms(t) + " is above " + JMETER_TOLERATED + "=" + ms(f)
                    + ", so neither is used");
            t = DEFAULT.satisfied;
            f = DEFAULT.tolerated;
        }
        Double override = number(properties, PROPERTY, problems);
        if (override != null && override > f) {
            problems.add(PROPERTY + "=" + ms(override) + " is above F, " + ms(f) + " ms, and is not used (to use it, set "
                    + JMETER_TOLERATED + " to " + ms(override) + " or more)");
        } else if (override != null) {
            t = override;
        }
        ApdexThresholds used = new ApdexThresholds(t, f);
        for (String problem : problems) {
            warn.accept(problem + ": the Apdex uses " + used.inShort());
        }
        return used;
    }

    /** The three properties as they read now, an unset one as null: what a later rebuild of this run is given. */
    public static Map<String, String> properties(Function<String, String> properties) {
        Map<String, String> read = new LinkedHashMap<>();
        for (String name : new String[] {PROPERTY, JMETER_SATISFIED, JMETER_TOLERATED}) {
            read.put(name, properties.apply(name));
        }
        return Collections.unmodifiableMap(read);
    }

    /** {@code T 500 ms, F 1500 ms}: what the page writes on the Apdex card. */
    public String inShort() {
        return "T " + ms(satisfied) + " ms, F " + ms(tolerated) + " ms";
    }

    /** The same in a sentence, with JMeter's names for the two: the card's and the Apdex column's title. */
    public String inWords() {
        return "Satisfied up to " + ms(satisfied) + " ms (T, the toleration threshold), tolerating up to " + ms(tolerated)
                + " ms (F, the frustration threshold). A failed sample is frustrated, whatever its time.";
    }

    private static Double number(Function<String, String> properties, String name, List<String> problems) {
        String value = properties.apply(name);
        if (value == null || value.trim().isEmpty()) {
            return null;
        }
        try {
            double number = Double.parseDouble(value.trim());
            if (usable(number)) {
                return number;
            }
        } catch (NumberFormatException e) {
            // said below, as a number that is no threshold is
        }
        problems.add(name + "=" + value.trim() + " is not a number of ms above 0 and is not used");
        return null;
    }

    private static boolean usable(double ms) {
        return ms > 0 && ms < Double.POSITIVE_INFINITY;
    }

    private static String ms(double value) {
        return FormatUtil.formatNumber(value);
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof ApdexThresholds && ((ApdexThresholds) o).satisfied == satisfied
                && ((ApdexThresholds) o).tolerated == tolerated;
    }

    @Override
    public int hashCode() {
        return Double.hashCode(satisfied) * 31 + Double.hashCode(tolerated);
    }

    @Override
    public String toString() {
        return inShort();
    }
}
