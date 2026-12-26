package com.jmeterwebinsightreport.core.servermetrics.collect;

import com.jmeterwebinsightreport.core.servermetrics.ServerKpiEvaluator;
import com.jmeterwebinsightreport.core.servermetrics.catalogue.ToolName;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;

/**
 * How one tool's number becomes the catalogue's ({@code wir-collect --csv FILE --from TOOL}): one
 * instance's rows, as the file holds them, turned into points in the catalogue's unit by the
 * {@link ToolName.Kind kind} of number the tool hands over, then multiplied by the
 * {@link ToolName#scale() scale}. Pure. Which name the rows were read under is {@link CsvSource}'s
 * call; this only converts them.
 *
 * <ul>
 *   <li>{@code gauge} and {@code rate} (a rate already per second): the value times the scale.</li>
 *   <li>{@code counter}, a raw cumulative count: a rate per second between consecutive values,
 *       {@code (v1 - v0) / seconds}, stamped at the later one. A value below the one before it is
 *       a reset, counted from zero: {@code v1 / seconds}. The first value has nothing before it and
 *       gives no point. A gap is skipped, and the next value is taken from the last one before
 *       it.</li>
 *   <li>{@code sum-per-period}, a sum over the export's period: divided by the period in seconds,
 *       which is the instance's most common spacing between rows (the smaller on a tie), a gap's row
 *       included, since an empty period is still one of the export's. An instance of one row has
 *       no spacing, and the source's step stands in.</li>
 * </ul>
 *
 * So a 0-1 fraction the catalogue reads as % declares {@code scale 100}. A metric the catalogue reads per
 * minute ({@link ToolName#perMinute()}) declares {@code scale 60} and is counted, not multiplied up:
 * {@link #countInTheMinute}.
 *
 * <p>Applied to the instance's whole series, before the run's window is applied: a counter's first
 * rate in the window is the difference from the row before it, which the window would drop. A gap
 * is no point in what comes back, as a gap is no point anywhere in a payload.
 */
final class Conversion {

    private Conversion() {
    }

    /**
     * @param rows                 timestamp to value, a null value a gap — an instance as
     *                             {@link CsvSource} indexes it, ascending
     * @param fallbackPeriodMillis a sum-per-period instance's period when it has one row: the
     *                             source's step. A sum with no period above 0 to divide by gives
     *                             no point.
     */
    static TreeMap<Long, Double> toCatalogueUnit(NavigableMap<Long, Double> rows, ToolName.Kind kind, double scale,
                                                 long fallbackPeriodMillis) {
        TreeMap<Long, Double> out = new TreeMap<>();
        switch (kind) {
            case COUNTER: {
                Long t0 = null;
                double v0 = 0;
                for (Map.Entry<Long, Double> r : rows.entrySet()) {
                    Double v1 = r.getValue();
                    if (v1 == null) {
                        continue;   // a gap: the next value is taken from the last one before it
                    }
                    long t1 = r.getKey();
                    if (t0 != null) {
                        double seconds = (t1 - t0) / 1000.0;
                        // Below the last value: the counter restarted, and counted v1 since.
                        double counted = v1 >= v0 ? v1 - v0 : v1;
                        out.put(t1, counted / seconds * scale);
                    }
                    t0 = t1;
                    v0 = v1;
                }
                return out;
            }
            case SUM_PER_PERIOD: {
                long period = period(rows, fallbackPeriodMillis);
                if (period <= 0) {
                    return out;
                }
                double seconds = period / 1000.0;
                for (Map.Entry<Long, Double> r : rows.entrySet()) {
                    if (r.getValue() != null) {
                        out.put(r.getKey(), r.getValue() / seconds * scale);
                    }
                }
                return out;
            }
            default:   // GAUGE, RATE
                for (Map.Entry<Long, Double> r : rows.entrySet()) {
                    if (r.getValue() != null) {
                        out.put(r.getKey(), r.getValue() * scale);
                    }
                }
                return out;
        }
    }

    /**
     * A metric that counts events per minute: at each row, the count over the 60 seconds that end there, from every
     * row in them. The growth between two neighbouring rows multiplied up to a minute was a speed and not a count: one
     * event read 6 at a row every 10 seconds (F-700). A row that reaches back past the minute gives the part of its
     * count that its part of the minute is, so rows more than a minute apart read as their average minute, as they did.
     *
     * <p>A row's count is a counter's growth since the row before it, a sum as it is, and a rate times the seconds
     * since the row before it, at most the export's period.
     *
     * <p>What ended before the run is not the run's, so in the run's first minute, and in an instance's own where it
     * starts later, no whole minute of it lies behind a row yet. Counted from 0 there, a server that does the same all
     * the time would climb in every reducer but {@code max}. Such a row reads the 60 seconds behind it, the time before
     * the run included, as Prometheus' {@code increase(x[1m])} does, but never more than the first minute held: an event
     * before a quiet run stays out, and {@code max} has the right number. Where the rows don't reach back 60 seconds, the
     * time they miss is taken to have gone on at the pace of the time they hold. So a row never reads less than the run
     * had counted by then, a steady count is steady from its first row on, and a burst lasts a minute, as later in the run.
     *
     * @param runStart the run's start by the clock of the rows
     * @param runEnd   the run's end by the same clock: a row after it is no part of a first minute
     */
    static TreeMap<Long, Double> countInTheMinute(NavigableMap<Long, Double> rows, ToolName.Kind kind, double scale,
                                                  long fallbackPeriodMillis, long runStart, long runEnd) {
        long period = kind == ToolName.Kind.COUNTER ? 0 : period(rows, fallbackPeriodMillis);
        if (kind == ToolName.Kind.GAUGE || (kind != ToolName.Kind.COUNTER && period <= 0)) {
            return toCatalogueUnit(rows, kind, scale, fallbackPeriodMillis);
        }
        List<double[]> counts = counts(rows, kind, period);
        int first = 0;   // the run's first row
        while (first < counts.size() && counts.get(first)[1] < runStart) {
            first++;
        }
        double wholeAt = first < counts.size() ? counts.get(first)[0] + 60_000 : 0;
        double firstMinute = 0;
        for (int i = first; i < counts.size() && counts.get(i)[1] <= runEnd && counts.get(i)[0] < wholeAt; i++) {
            firstMinute += within(counts.get(i), wholeAt - 60_000, wholeAt);
        }
        TreeMap<Long, Double> out = new TreeMap<>();
        for (int i = 0; i < counts.size(); i++) {
            double t = counts.get(i)[1];
            double counted;
            if (i >= first && t < wholeAt && t <= runEnd) {
                double held = t - Math.max(t - 60_000, counts.get(0)[0]);
                counted = Math.min(firstMinute, inTheMinuteTo(counts, 0, i) * 60_000 / held);
            } else {
                counted = inTheMinuteTo(counts, i < first ? 0 : first, i);
            }
            out.put((long) t, ServerKpiEvaluator.fifteenDigits(counted * scale / 60));
        }
        return out;
    }

    /** What each row counted: from when, to when (the row's own time), and how many. */
    private static List<double[]> counts(NavigableMap<Long, Double> rows, ToolName.Kind kind, long period) {
        List<double[]> counts = new ArrayList<>();
        Long t0 = null;
        double v0 = 0;
        for (Map.Entry<Long, Double> r : rows.entrySet()) {
            if (r.getValue() == null) {
                continue;
            }
            long t = r.getKey();
            double v = r.getValue();
            if (kind == ToolName.Kind.SUM_PER_PERIOD) {
                counts.add(new double[] {t - period, t, v});
            } else if (kind == ToolName.Kind.RATE) {
                long from = t0 == null ? t - period : Math.max(t0, t - period);
                counts.add(new double[] {from, t, v * (t - from) / 1000.0});
            } else if (t0 != null) {   // a counter's first value has nothing before it to count from
                counts.add(new double[] {t0, t, v >= v0 ? v - v0 : v});
            }
            t0 = t;
            v0 = v;
        }
        return counts;
    }

    /** The count of the 60 seconds that end at row {@code to}, of the rows from {@code from} on. */
    private static double inTheMinuteTo(List<double[]> counts, int from, int to) {
        double end = counts.get(to)[1];
        double counted = 0;
        for (int i = to; i >= from && counts.get(i)[1] > end - 60_000; i--) {
            counted += within(counts.get(i), end - 60_000, end);
        }
        return counted;
    }

    /** The part of a row's count that fell between two times, the row's events spread evenly over its own time. */
    private static double within(double[] count, double from, double to) {
        double shared = Math.min(count[1], to) - Math.max(count[0], from);
        return shared <= 0 ? 0 : count[2] * (shared / (count[1] - count[0]));
    }

    /**
     * The export's period for one instance, in milliseconds: its most common spacing between
     * consecutive rows, the smaller on a tie, a gap's row counted as a row
     * ({@link Coverage#mostCommonSpacing}, the rule {@code wir-collect}'s spacing line reads by);
     * {@code fallbackPeriodMillis} when it has fewer than two.
     */
    static long period(NavigableMap<Long, Double> rows, long fallbackPeriodMillis) {
        return rows.size() < 2 ? fallbackPeriodMillis : Coverage.mostCommonSpacing(rows.keySet());
    }
}
