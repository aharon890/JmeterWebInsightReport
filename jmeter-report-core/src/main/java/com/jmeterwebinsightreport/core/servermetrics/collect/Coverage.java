package com.jmeterwebinsightreport.core.servermetrics.collect;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * How much of a window a series actually covers — the figure every KPI row shows and the
 * floor every KPI is judged against.
 *
 * <p>Expected points: one per step from {@code start} to {@code end} inclusive. Actual points:
 * the distinct slots that carry at least one point, across every instance — an instance that
 * vanished halfway through still counts for the half it was there, and two instances in the
 * same slot count once. A point belongs to the slot whose centre is nearest, so a point within
 * half a step of {@code start} or {@code end} covers the edge slot: the source's grid and the
 * JTL's millisecond edges never align, and under a floor rule the last slot of every run was
 * unreachable and no series could ever reach 100%. Points further out are ignored, not
 * penalised — a source that returns a little extra around the edges is normal.
 *
 * <p>By slot rather than by raw count, so a source that answers at a finer step than declared
 * cannot report 200% and a coarser one cannot hide a gap behind duplicates.
 */
public final class Coverage {

    private Coverage() {
    }

    /**
     * A series' own spacing, in milliseconds, or 0 when it cannot be read (spec 007, FR-003): the most common gap
     * between each instance's consecutive times ({@link #pooledSpacingCounts}), taken when it occurs at least twice
     * and is at least half of all gaps. Three points at one spacing are enough, as a Grafana panel shows three points
     * as a line; two say nothing, and a millisecond-jittered export, where no gap repeats, reads as not known rather
     * than as a spacing of 15001 ms. The one rule for the collector ({@code CsvSource.intervalOfAll}) and the judge
     * ({@code ServerKpiEvaluator}); the page's {@code readableSpacing} mirrors it.
     */
    public static long readableSpacingMillis(Iterable<? extends Iterable<Long>> instancesAscending) {
        long[] counts = pooledSpacingCounts(instancesAscending);
        return counts[1] >= 2 && counts[1] * 2 >= counts[2] ? counts[0] : 0;
    }

    /**
     * The spacing a series is counted on (spec 007, FR-003): a given step - or a payload that does not say where its
     * step came from, written before it could - is the tester's, and wins; otherwise the series' own
     * {@link #readableSpacingMillis}; else, for a step asked of Prometheus or a recording, that step; else 0, not
     * known. {@code times} is each instance's times, ascending. The judge and the collector both ask it; the page's
     * {@code rowSpacing} mirrors it.
     */
    public static long spacingFor(String stepFrom, long stepMillis, List<List<Long>> times) {
        if (stepFrom == null || "given".equals(stepFrom)) {
            return Math.max(0, stepMillis);
        }
        long own = readableSpacingMillis(times);
        if (own > 0) {
            return own;
        }
        return "asked".equals(stepFrom) ? Math.max(0, stepMillis) : 0;
    }

    /** Each instance's times inside {@code [from, to]}, ascending: what {@link #spacingFor} reads. */
    public static List<List<Long>> timesInside(List<ServerMetricsPayload.InstanceRecord> instances, long from,
                                               long to) {
        List<List<Long>> all = new ArrayList<>();
        for (ServerMetricsPayload.InstanceRecord inst : instances) {
            List<Long> times = new ArrayList<>();
            for (ServerMetricsPayload.Point p : inst.getPoints()) {
                if (p.getTs() >= from && p.getTs() <= to) {
                    times.add(p.getTs());
                }
            }
            java.util.Collections.sort(times);
            all.add(times);
        }
        return all;
    }

    /**
     * What a series' points in {@code [from, to]} stand on (spec 007, FR-004), counted on the data's own grid: it
     * starts at the first point inside and repeats every {@code spacing} both ways; a point belongs to the nearest
     * grid time (the last one inside when the nearest is past {@code to}); the expected points are the grid times
     * inside {@code [from, to]}, and the covered ones those holding a point of any instance, so two instances at one
     * grid time count once. A hole is two or more uncovered grid times in a row, as Grafana's alerting waits two
     * intervals before it calls a series NoData; the longest is named from the last point before it to the first
     * point after it, or from/to the edge, the earliest on a tie. With {@code spacing} 0 the points are distinct
     * times and nothing else is claimed. Memory follows the points, never {@code (to - from) / spacing}. The page's
     * {@code dataFigures} mirrors it, held by the server parity vectors.
     */
    public static Figures over(List<ServerMetricsPayload.InstanceRecord> instances, long from, long to,
                               long spacing) {
        java.util.TreeSet<Long> times = new java.util.TreeSet<>();
        for (ServerMetricsPayload.InstanceRecord inst : instances) {
            for (ServerMetricsPayload.Point p : inst.getPoints()) {
                if (p.getTs() >= from && p.getTs() <= to) {
                    times.add(p.getTs());
                }
            }
        }
        long step = Math.max(0, spacing);
        if (times.isEmpty()) {
            return new Figures(0, -1, step, null, null, null, null);
        }
        long first = times.first();
        long last = times.last();
        if (step == 0) {
            return new Figures(times.size(), -1, 0, first, last, null, null);
        }
        // An unbounded judged time (no window) ends at the data's own first and last point.
        long start = from == Long.MIN_VALUE ? first : from;
        long end = to == Long.MAX_VALUE ? last : to;
        long before = (first - start) / step;
        long after = (end - first) / step;
        // Covered grid times, counted from the first point, each with its earliest and latest point.
        TreeMap<Long, long[]> covered = new TreeMap<>();
        for (long t : times) {
            long k = Math.min(after, Math.round((t - first) / (double) step));
            long[] seen = covered.get(k);
            if (seen == null) {
                covered.put(k, new long[] {t, t});
            } else {
                seen[1] = t;
            }
        }
        long longest = 1;
        Long gapFrom = null;
        Long gapTo = null;
        if (before > longest) {
            longest = before;
            gapFrom = start;
            gapTo = first;
        }
        long previous = 0;
        long previousLast = covered.get(0L)[1];
        for (Map.Entry<Long, long[]> e : covered.tailMap(0L, false).entrySet()) {
            long empty = e.getKey() - previous - 1;
            if (empty > longest) {
                longest = empty;
                gapFrom = previousLast;
                gapTo = e.getValue()[0];
            }
            previous = e.getKey();
            previousLast = e.getValue()[1];
        }
        if (after - previous > longest) {
            gapFrom = previousLast;
            gapTo = end;
        }
        return new Figures(covered.size(), before + after + 1, step, first, last, gapFrom, gapTo);
    }

    /**
     * {@link #over}'s answer: the points a verdict stands on, the grid times expected, the spacing they were counted
     * on, the first and last point and the longest hole. Times are epoch milliseconds; {@code null} where not known.
     */
    public static final class Figures {
        private final int points;
        private final long expected;
        private final long spacingMillis;
        private final Long firstPoint;
        private final Long lastPoint;
        private final Long gapFrom;
        private final Long gapTo;

        public Figures(int points, long expected, long spacingMillis, Long firstPoint, Long lastPoint,
                       Long gapFrom, Long gapTo) {
            this.points = points;
            this.expected = expected;
            this.spacingMillis = spacingMillis;
            this.firstPoint = firstPoint;
            this.lastPoint = lastPoint;
            this.gapFrom = gapFrom;
            this.gapTo = gapTo;
        }

        /** The grid times holding a point; with no spacing, the distinct times. */
        public int points() { return points; }

        /** The grid times inside the judged time, or -1 when no grid could be laid (no point, or no spacing). */
        public long expected() { return expected; }

        /** The spacing the points were counted on, or 0 when not known. */
        public long spacingMillis() { return spacingMillis; }

        public Long firstPoint() { return firstPoint; }

        public Long lastPoint() { return lastPoint; }

        public Long gapFrom() { return gapFrom; }

        public Long gapTo() { return gapTo; }

        /** {@code points / expected}; 0 with no point at all; NaN when the spacing is not known. */
        public double coverage() {
            if (points == 0) {
                return 0.0;
            }
            return expected > 0 ? (double) points / expected : Double.NaN;
        }

        /** True when a grid was laid, so coverage and holes mean something. */
        public boolean counted() {
            return expected > 0;
        }

        /**
         * What a verdict stands on, in the owner's words (spec 007, 2026-12-10): {@code on 9 points · one point every
         * 5 min · coverage 75% (9 of 12)}. JUnit's {@code points:} line writes it; the page's row detail mirrors it.
         */
        public String pointsText() {
            if (points == 0) {
                return "no point in the judged time";
            }
            StringBuilder s = new StringBuilder("on ").append(points).append(points == 1 ? " point" : " points");
            if (spacingMillis > 0) {
                s.append(" · one point every ").append(durationText(spacingMillis));
            }
            if (counted()) {
                s.append(" · coverage ").append(coverageText(points, expected));
            } else {
                s.append(" · spacing not known, so coverage is not counted");
            }
            return s.toString();
        }

        /**
         * The longest hole, {@code no point between 2026-12-09T08:20:10Z and 2026-12-09T08:40:10Z (1200 s)}, its
         * times in UTC to the second as the JSON writes a time; {@code null} when there is none.
         */
        public String gapText() {
            if (gapFrom == null || gapTo == null) {
                return null;
            }
            return "no point between " + secondsUtc(gapFrom) + " and " + secondsUtc(gapTo)
                    + " (" + Math.round((gapTo - gapFrom) / 1000.0) + " s)";
        }

        private static String secondsUtc(long epochMillis) {
            return java.time.Instant.ofEpochMilli(epochMillis).truncatedTo(java.time.temporal.ChronoUnit.SECONDS)
                    .toString();
        }

        /**
         * {@code 75% (9 of 12)}: the share written down to a whole percent, so 249 of 250 never reads 100%, and an
         * 89.5% coverage never reads as reaching a minimum of 90%. The page's {@code coverageText} mirrors it.
         */
        public static String coverageText(long covered, long expected) {
            long percent = covered >= expected ? 100 : (long) Math.floor(100.0 * covered / expected);
            return percent + "% (" + covered + " of " + expected + ")";
        }

        /** A spacing in the words a tester reads: {@code 250 ms}, {@code 15 s}, {@code 5 min}, {@code 2 h}. */
        public static String durationText(long millis) {
            if (millis % 3_600_000 == 0) {
                return (millis / 3_600_000) + " h";
            }
            if (millis % 60_000 == 0) {
                return (millis / 60_000) + " min";
            }
            if (millis % 1_000 == 0) {
                return (millis / 1_000) + " s";
            }
            return millis + " ms";
        }
    }

    /**
     * How far apart a series' points are, in milliseconds: the
     * {@linkplain #pooledSpacingCounts most common gap over every instance's points together}; 0 when no
     * instance has two points. Pooled (5.9, N6): one sparse instance beside dense ones does not make
     * the series coarse, as Grafana's interval does not follow the sparsest series, and one short-lived
     * dense instance does not make it fine either (the Stage 5 review). What
     * {@code wir-collect} compares with {@code --step}: an export at a panel's 60 s interval, counted
     * in 15 s slots, covers a quarter of them at most and reads LOW_COVERAGE for a reason nothing
     * else says.
     */
    public static long spacingMillis(List<ServerMetricsPayload.InstanceRecord> instances) {
        List<List<Long>> perInstance = new ArrayList<>();
        for (ServerMetricsPayload.InstanceRecord inst : instances) {
            List<Long> times = new ArrayList<>();
            for (ServerMetricsPayload.Point p : inst.getPoints()) {
                times.add(p.getTs());
            }
            perInstance.add(times);
        }
        return pooledSpacingCounts(perInstance)[0];
    }

    /**
     * The most common gap between consecutive timestamps, which ascend: the smaller on a tie, and 0
     * when there is no gap above 0. The one rule for a series' spacing ({@link #spacingMillis}) and for an
     * export's period where its rows tell it ({@code Conversion.period}), so the two cannot disagree.
     */
    static long mostCommonSpacing(Iterable<Long> ascending) {
        return spacingCounts(ascending)[0];
    }

    /**
     * {@link #mostCommonSpacing}'s answer with what it was decided from: {@code {spacing, how many
     * gaps were that spacing, how many gaps there were}}. {@code CsvSource.intervalOf} floors a
     * measured step on the last two, so it counts with this rule rather than a copy of it.
     */
    static long[] spacingCounts(Iterable<Long> ascending) {
        return pooledSpacingCounts(java.util.Collections.singletonList(ascending));
    }

    /**
     * {@link #spacingCounts} over several instances' rows at once: each instance's own gaps (never one
     * between two instances), counted together. The most common gap over a series' rows is its
     * interval (5.9): one sparse instance beside dense ones does not coarsen it, and one short-lived
     * dense instance does not re-grid it either (the Stage 5 review: "the finest instance" let a pod
     * that lived 15 s at 5 s set a 5 s step for an hour of 15 s rows).
     */
    static long[] pooledSpacingCounts(Iterable<? extends Iterable<Long>> instancesAscending) {
        TreeMap<Long, Integer> spacings = new TreeMap<>();
        int gaps = 0;
        for (Iterable<Long> ascending : instancesAscending) {
            Long previous = null;
            for (Long t : ascending) {
                if (previous != null && t > previous) {
                    spacings.merge(t - previous, 1, Integer::sum);
                    gaps++;
                }
                previous = t;
            }
        }
        long common = 0;
        int most = 0;
        // Ascending, and only a strictly larger count replaces: a tie keeps the smaller spacing.
        for (Map.Entry<Long, Integer> e : spacings.entrySet()) {
            if (e.getValue() > most) {
                most = e.getValue();
                common = e.getKey();
            }
        }
        return new long[] {common, most, gaps};
    }
}
