package com.jmeterwebinsightreport.core.servermetrics.collect;

import com.jmeterwebinsightreport.core.servermetrics.ServerKpiEvaluator;
import com.jmeterwebinsightreport.core.servermetrics.ServerSource;
import com.jmeterwebinsightreport.core.servermetrics.catalogue.ToolName;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Objects;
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
 *       which is the spacing its rows keep, a gap's row included, since an empty period is still one of
 *       the export's. Where they keep none, as one row alone, the source's step stands in
 *       ({@link #period}).</li>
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

    private static final long A_MINUTE = 60_000;

    private Conversion() {
    }

    /**
     * @param rows                 timestamp to value, a null value a gap — an instance as
     *                             {@link CsvSource} indexes it, ascending
     * @param step                 the source's step: a sum-per-period instance's period when its rows
     *                             don't show one. A sum with no period above 0 to divide by gives no
     *                             point.
     * @param stepFrom             who said the step ({@code ServerSource.STEP_*}), null when nobody recorded it
     */
    static TreeMap<Long, Double> toCatalogueUnit(NavigableMap<Long, Double> rows, ToolName.Kind kind, double scale,
                                                 long step, String stepFrom) {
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
                long period = period(rows, step, stepFrom, false);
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
     * A row that only just reaches over the edge is all in or all out ({@link #aHair}): six rows of 9,999 ms are a minute.
     *
     * <p>A row's count is a counter's growth since the row before it, a sum as it is, and a rate times the seconds
     * since the row before it, at most the export's {@link #period period}.
     *
     * <p>What ended before the run is not the run's, so in the run's first minute, and in an instance's own where it
     * starts later, no whole minute of it lies behind a row yet. Counted from 0 there, a server that does the same all
     * the time would climb in every reducer but {@code max}. Such a row reads the 60 seconds behind it, the time before
     * the run included, as Prometheus' {@code increase(x[1m])} does, but never more than the first minute held: an event
     * before a quiet run stays out, and {@code max} has the right number. Where the rows don't reach back 60 seconds, the
     * time they miss is taken to have gone on at the pace of the time they hold. So a row never reads less than the run
     * had counted by then, a steady count is steady from its first row on, and a burst lasts a minute, as later in the run.
     * An event before the run can only make a number the run reaches itself begin earlier.
     *
     * @param runStart the run's start by the clock of the rows
     * @param runEnd   the run's end by the same clock: a row after it is no part of a first minute
     */
    static TreeMap<Long, Double> countInTheMinute(NavigableMap<Long, Double> rows, ToolName.Kind kind, double scale,
                                                  long step, String stepFrom, long runStart, long runEnd) {
        long period = kind == ToolName.Kind.RATE ? ratePeriod(rows, step, stepFrom)
                : kind == ToolName.Kind.COUNTER ? 0 : period(rows, step, stepFrom, true);
        if (kind == ToolName.Kind.GAUGE || (kind != ToolName.Kind.COUNTER && period <= 0)) {
            return toCatalogueUnit(rows, kind, scale, step, stepFrom);
        }
        List<double[]> counts = counts(rows, kind, period);
        int first = 0;   // the run's first row
        while (first < counts.size() && counts.get(first)[1] < runStart) {
            first++;
        }
        double wholeAt = first < counts.size() ? counts.get(first)[0] + A_MINUTE : 0;
        double firstMinute = 0;
        for (int i = first; i < counts.size() && counts.get(i)[1] <= runEnd && counts.get(i)[0] < wholeAt; i++) {
            firstMinute += within(counts.get(i), wholeAt - A_MINUTE, wholeAt);
        }
        TreeMap<Long, Double> out = new TreeMap<>();
        for (int i = 0; i < counts.size(); i++) {
            double t = counts.get(i)[1];
            double counted;
            if (i >= first && t < wholeAt && t <= runEnd) {
                double held = t - counts.get(0)[0];   // by the file, of the 60 seconds
                counted = inTheMinuteTo(counts, 0, i);
                counted = Math.min(firstMinute, held > A_MINUTE - aHair(A_MINUTE) ? counted : counted * A_MINUTE / held);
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
            if (kind != ToolName.Kind.COUNTER) {
                long from = t0 == null || t - t0 > period + aHair(period) ? t - period : t0;
                counts.add(new double[] {from, t, kind == ToolName.Kind.RATE ? v * (t - from) / 1000.0 : v});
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
        for (int i = to; i >= from && counts.get(i)[1] > end - A_MINUTE; i--) {
            counted += within(counts.get(i), end - A_MINUTE, end);
        }
        return counted;
    }

    /**
     * The part of a row's count that fell between two times, the row's events spread evenly over its own time: all of it,
     * or none, where only {@linkplain #aHair a hair} of the row is on the other side.
     */
    private static double within(double[] count, double from, double to) {
        double length = count[1] - count[0];
        double shared = Math.min(count[1], to) - Math.max(count[0], from);
        return shared <= aHair(length) ? 0 : shared >= length - aHair(length) ? count[2] : count[2] * (shared / length);
    }

    /**
     * How far off its time a row may be: a tenth of the row, a second at most. A tool stamps a row when it reads the
     * value, or to the second, so rows every 10 seconds are 9,996 or 10,004 ms apart, or 11 s; a sliver of a seventh row
     * made one event a minute 1.0007 and failed "more than 1".
     */
    private static double aHair(double millis) {
        return Math.min(millis / 10, 1_000);
    }

    /**
     * The period of an export of sums for one instance, in milliseconds. Its rows tell it, by the spacing they keep, where
     * the file has a row for a period with no event (a 0 or a gap's), or where one spacing is at least half of all
     * ({@link Coverage#readableSpacingMillis}). A file that leaves those periods out has rows as far apart as its events:
     * two of them 3 minutes apart don't make a period of 3 minutes. The step is the period then.
     *
     * <p>For a {@code count}, a step the tester gave also wins where the rows are only {@linkplain #aHair a hair} off it,
     * where they keep no spacing (a single 0 among them shows none), and over a spacing of several steps when no row is
     * empty: events as far apart every time, as a job run by the clock leaves them. Where nobody said the step (15 s stands
     * in), the spacing is still taken for the period, for a count only up to a minute and if every row keeps it: the two
     * rows of a short run.
     */
    static long period(NavigableMap<Long, Double> rows, long step, String stepFrom, boolean count) {
        long spacing = Coverage.mostCommonSpacing(rows.keySet());   // 0 with fewer than two rows
        if (spacing <= 0) {
            return step;
        }
        boolean said = count && given(step, stepFrom);
        long kept = Coverage.readableSpacingMillis(Collections.singletonList(rows.keySet()));
        if (said && (kept == 0 || Math.abs(spacing - step) <= aHair(step))) {
            return step;
        }
        if (rows.values().stream().anyMatch(v -> v == null || v == 0)) {
            return spacing;
        }
        if (kept > 0) {
            return said && step < kept && kept % step == 0 ? step : kept;
        }
        boolean even = rows.lastKey() - rows.firstKey() <= (rows.size() - 1) * (spacing + aHair(spacing));
        boolean unsaid = step <= 0 || ServerSource.STEP_ASSUMED.equals(stepFrom);
        return unsaid && (!count || (spacing <= A_MINUTE && even)) ? spacing : step;
    }

    /**
     * How long a rate's row stands for, in milliseconds, for a count: a rate times a time that is too short is a count too
     * low, and a run that should fail passes unseen. So the spacing its rows with a value keep is the period up to a minute,
     * whatever the step says: a step of 10 s on a row a minute read 2 for 12. A blank cell says nothing, as Grafana's wide
     * file has one in every row of another column. In a file without its empty periods, events half of which are as far
     * apart can't be told from such an export, and read too high.
     *
     * <p>Beyond a minute, and where the rows keep no spacing, the step the tester gave is the period, as in
     * {@link #period}: two deadlocks 3 minutes apart read 6 by their distance. Where the tester gave none it is the rows'
     * spacing, and a minute for one row alone: too high rather than too low.
     */
    static long ratePeriod(NavigableMap<Long, Double> rows, long step, String stepFrom) {
        TreeMap<Long, Double> read = new TreeMap<>(rows);
        read.values().removeIf(Objects::isNull);
        long kept = Coverage.readableSpacingMillis(Collections.singletonList(read.keySet()));
        if (given(step, stepFrom)) {
            return kept > 0 && kept <= A_MINUTE && Math.abs(kept - step) > aHair(step) ? kept : period(read, step, stepFrom, true);
        }
        long spacing = Coverage.mostCommonSpacing(read.keySet());
        return spacing > 0 ? spacing : A_MINUTE;
    }

    /** Whether the step is the tester's word. A source that doesn't say who gave it is taken to hold that ({@link Coverage#spacingFor}). */
    private static boolean given(long step, String stepFrom) {
        return step > 0 && (stepFrom == null || ServerSource.STEP_GIVEN.equals(stepFrom));
    }
}
