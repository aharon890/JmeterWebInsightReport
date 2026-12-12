package com.jmeterwebinsightreport.report.generator;

import com.jmeterwebinsightreport.core.servermetrics.ServerKpiEvaluator;

/**
 * {@code webinsight.report.server.minimumpoints} (spec 006, C7): the fewest step slots of the judged window a
 * server assert is judged on. Absent, or empty, is no minimum: an assert is judged on the points it has, as
 * Grafana judges any data and Datadog's {@code require_full_window} defaults to false. Under the minimum the
 * assert is NOT_JUDGED / TOO_FEW_POINTS, which never fails a build.
 *
 * <p>Read once, by the generator, through the configuration's properties, which every path hands it: JMeter's on
 * the listener, {@code -g} and the GUI's Rebuild, the command line's on {@code build-report}. A value that is not
 * a whole number of 1 or more is ignored, and {@link PropertyCheck} says so on the paths that check properties.
 */
public final class MinimumPoints {

    /** The property's name, the one the TOO_FEW_POINTS sentence names. */
    public static final String PROPERTY = ServerKpiEvaluator.MINIMUM_POINTS_PROPERTY;

    private MinimumPoints() {
    }

    /** The minimum, or null for none: absent, empty, or a value that is not a whole number of 1 or more. */
    public static Integer parse(String raw) {
        if (raw == null) {
            return null;
        }
        String value = raw.trim();
        if (value.isEmpty() || value.length() > 10 || !value.matches("[0-9]+")) {
            return null;
        }
        long n = Long.parseLong(value);
        return n >= 1 && n <= Integer.MAX_VALUE ? Integer.valueOf((int) n) : null;
    }

    /** The WARNING a value that sets no minimum is reported with, or null when it is a minimum or empty. */
    public static String problem(String raw) {
        if (raw == null || raw.trim().isEmpty() || parse(raw) != null) {
            return null;
        }
        return PROPERTY + " = \"" + raw + "\" is not a whole number of 1 or more, so it is ignored: every server "
                + "assert is judged on the points it has";
    }
}
