package com.jmeterwebinsightreport.core.servermetrics.collect;

import com.jmeterwebinsightreport.core.servermetrics.ServerKpiEvaluator;
import com.jmeterwebinsightreport.core.servermetrics.catalogue.ToolName;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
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
     * <p>In the run's first minute, and in an instance's own where it starts later, no whole minute lies behind a row
     * yet. Its rows read what that minute held once it was whole (a run over before that: what it held). As a count
     * that climbs from 0 they told of a climb that did not happen, in every reducer but {@code max}.
     *
     * @param runStart the run's start by the clock of the rows. A row inside the run leaves out the rows that ended
     *                 before it: what happened in the minute before the run is not the run's.
     * @param runEnd   the run's end by the same clock: a row after it completes no first minute
     */
    static TreeMap<Long, Double> countInTheMinute(NavigableMap<Long, Double> rows, ToolName.Kind kind, double scale,
                                                  long fallbackPeriodMillis, long runStart, long runEnd) {
        long period = kind == ToolName.Kind.COUNTER ? 0 : period(rows, fallbackPeriodMillis);
        if (kind == ToolName.Kind.GAUGE || (kind != ToolName.Kind.COUNTER && period <= 0)) {
            return toCatalogueUnit(rows, kind, scale, fallbackPeriodMillis);
        }
        TreeMap<Long, Double> out = new TreeMap<>();
        Deque<double[]> minute = new ArrayDeque<>();   // start, end, count
        List<Long> firstMinute = new ArrayList<>();
        double wholeFirstMinute = 0;
        boolean inFirstMinute = true;
        long wholeAt = 0;
        Long t0 = null;
        double v0 = 0;
        for (Map.Entry<Long, Double> r : rows.entrySet()) {
            if (r.getValue() == null) {
                continue;
            }
            long t = r.getKey();
            double v = r.getValue();
            if (kind == ToolName.Kind.COUNTER) {
                if (t0 != null) {
                    minute.add(new double[] {t0, t, v >= v0 ? v - v0 : v});
                }
            } else if (kind == ToolName.Kind.RATE) {
                long from = t0 == null ? t - period : Math.max(t0, t - period);
                minute.add(new double[] {from, t, v * (t - from) / 1000.0});
            } else {
                minute.add(new double[] {t - period, t, v});
            }
            boolean first = t0 == null;
            t0 = t;
            v0 = v;
            if (first && kind == ToolName.Kind.COUNTER) {
                continue;   // nothing before it to count from
            }
            long minuteStart = t - 60_000;
            while (minute.peek()[1] <= minuteStart || (t >= runStart && minute.peek()[1] < runStart)) {
                minute.remove();
            }
            double counted = 0;
            for (double[] c : minute) {
                counted += c[0] >= minuteStart ? c[2] : c[2] * (c[1] - minuteStart) / (c[1] - c[0]);
            }
            double read = ServerKpiEvaluator.fifteenDigits(counted * scale / 60);
            out.put(t, read);
            if (inFirstMinute && t >= runStart && t <= runEnd) {
                if (firstMinute.isEmpty()) {
                    wholeAt = (long) minute.peek()[0] + 60_000;
                }
                // The last row before the minute is whole can hold more than the first after it, whose minute moved on
                wholeFirstMinute = Math.max(wholeFirstMinute, read);
                inFirstMinute = t < wholeAt;
                if (inFirstMinute) {
                    firstMinute.add(t);
                }
            }
        }
        for (Long t : firstMinute) {
            out.put(t, wholeFirstMinute);
        }
        return out;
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
