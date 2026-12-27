package com.jmeterwebinsightreport.core.servermetrics.collect;

import com.jmeterwebinsightreport.core.assertion.AssertionStatus;
import com.jmeterwebinsightreport.core.assertion.Predicate;
import com.jmeterwebinsightreport.core.servermetrics.Across;
import com.jmeterwebinsightreport.core.servermetrics.KpiResult;
import com.jmeterwebinsightreport.core.servermetrics.Reducer;
import com.jmeterwebinsightreport.core.servermetrics.ServerGate;
import com.jmeterwebinsightreport.core.servermetrics.ServerKpi;
import com.jmeterwebinsightreport.core.servermetrics.ServerKpiEvaluator;
import com.jmeterwebinsightreport.core.servermetrics.ServerMetricsConfig;
import com.jmeterwebinsightreport.core.servermetrics.ServerSource;
import com.jmeterwebinsightreport.core.servermetrics.catalogue.CatalogueMetric;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.IntPredicate;
import java.util.function.IntUnaryOperator;
import java.util.stream.DoubleStream;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * F-700: a catalogue count "per minute" read from another tool's export is what happened in a minute, whatever the
 * distance between the export's rows. The true number comes from the export itself: the largest growth of the counter
 * between two rows at most 60 seconds apart. The growth between two neighbouring rows multiplied up to a minute, which
 * it was, reads one event as 6 from Telegraf's default of a row every 10 seconds.
 */
class PerMinuteFromAnExportTest {

    private static final long START = 1_700_000_000_000L;
    private static final int RUN = 300;

    /** When the events happen, in seconds after the run's start, and the most of them in any minute. */
    private static final Object[][] EVENTS = {
        {"one", 1, new double[] {130.5}},
        {"two, 40 s apart", 2, new double[] {100.5, 140.5}},
        {"five within 8 s", 5, new double[] {150.5, 152.5, 154.5, 156.5, 158.5}},
        {"twelve within 19 s, across a full minute", 12, IntStream.range(0, 12).mapToDouble(i -> 170.5 + 1.7 * i).toArray()},
        {"a steady 12 a minute", 12, IntStream.range(-12, 60).mapToDouble(i -> 2.5 + 5 * i).toArray()},
        {"a steady 4 a minute", 4, IntStream.range(-4, 20).mapToDouble(i -> 7.5 + 15 * i).toArray()},
    };

    /** As a job that runs by the clock leaves them. */
    private static final double[] EVERY_MINUTE = {125, 185, 245, 305, 365};

    /** No step said, or one read from another series of the file. */
    private static final Object[][] UNSAID = {{ServerSource.STEP_ASSUMED, 15_000L}, {ServerSource.STEP_MEASURED, 10_000L},
            {ServerSource.STEP_MEASURED, 300_000L}};

    @TempDir
    Path dir;

    @Test
    void aCountPerMinuteIsTheMostInAnyMinuteWhateverTheRowsSpacing() throws Exception {
        StringBuilder wrong = new StringBuilder();
        for (Object[] e : EVENTS) {
            int most = (Integer) e[1];
            for (int spacing : new int[] {10, 15, 30}) {
                assertEquals(most, mostInAMinute((double[]) e[2], spacing), e[0] + ": the export's own answer");
                for (String tool : new String[] {"telegraf", "datadog", "cloudwatch"}) {
                    // At the limit, and one on each side of it.
                    String read = judge(tool, (double[]) e[2], spacing, Predicate.of(Predicate.Op.GT, most))
                            + " " + judge(tool, (double[]) e[2], spacing, Predicate.of(Predicate.Op.GTE, most))
                            + " " + judge(tool, (double[]) e[2], spacing, Predicate.of(Predicate.Op.GTE, most + 1));
                    String right = "PASS " + (double) most + " FAIL " + (double) most + " PASS " + (double) most;
                    if (!right.equals(read)) {
                        wrong.append(tool).append(", a row every ").append(spacing).append(" s, ").append(e[0])
                                .append(": ").append(read).append(", not ").append(right).append('\n');
                    }
                }
            }
        }
        assertEquals("", wrong.toString());
    }

    @Test
    void rowsAMinuteOrMoreApartAreReadAsTheyWere() throws Exception {
        double[] burst = (double[]) EVENTS[3][2];
        for (String tool : new String[] {"telegraf", "datadog", "cloudwatch"}) {
            assertEquals("PASS 1.0", judge(tool, new double[] {130.5}, 60, Predicate.of(Predicate.Op.GT, 1)), tool);
            // The burst's minute is not in the file: 6 fell before the row at 180 s and 6 after it.
            assertEquals("PASS 6.0", judge(tool, burst, 60, Predicate.of(Predicate.Op.GT, 6)), tool);
            // 12 in the 100 s between two rows: 7.2 a minute.
            assertEquals("PASS 7.2", judge(tool, burst, 100, Predicate.of(Predicate.Op.GT, 7.2)), tool);
        }
    }

    /** The row that reaches over the run's start counts, as it did; the minute before it is not the run's. */
    @Test
    void whatHappenedBeforeTheRunIsNotCountedInItsFirstMinute() throws Exception {
        Predicate any = Predicate.of(Predicate.Op.GT, 0);
        for (String tool : new String[] {"telegraf", "datadog", "cloudwatch"}) {
            assertEquals("PASS 0.0", judge(tool, new double[] {-35.5}, 10, any), tool);
            assertEquals("PASS 0.0", judge(tool, new double[] {-10.5}, 10, any), tool);
            assertEquals("FAIL 1.0", judge(tool, new double[] {-3.5}, 10, any), tool);
            assertEquals("FAIL 1.0", judge(tool, new double[] {0.5}, 10, any), tool);
            assertEquals("FAIL 1.0", judge(tool, new double[] {299.5}, 10, any), tool);
        }
    }

    /**
     * The run's first minute reads as every later one, at every row of it: a count that climbs from 0 is no reading of
     * a server that does the same all the time, and pulled avg, min, slope and the low percentiles down with it. The
     * right number is Prometheus' {@code increase(x[1m])}, whose first point has the minute before the run: 12 at every
     * step, by its documented arithmetic (10 in the 50 s between the first and last sample of a minute, stretched to 60).
     */
    @Test
    void aSteadyCountReadsTheSameByEveryReducerInARunOfAnyLength() throws Exception {
        double[] twelveAMinute = IntStream.range(-36, 252).mapToDouble(i -> 2.5 + 5 * i).toArray();
        StringBuilder wrong = new StringBuilder();
        for (int run : new int[] {60, 120, 300, 1200}) {
            for (int spacing : new int[] {10, 60}) {
                for (String tool : new String[] {"telegraf", "datadog", "cloudwatch"}) {
                    for (String reducer : new String[] {"max", "avg", "min", "last", "p5", "p50", "p95", "slope"}) {
                        double right = reducer.equals("slope") ? 0 : 12;
                        // An export that reaches back before the run, and one of the run alone.
                        for (int from : new int[] {-180, 0}) {
                            if (reducer.equals("slope") && run == 60 && spacing == 60) {
                                continue;   // one or two points make no slope to judge
                            }
                            Export export = new Export(tool, twelveAMinute, spacing, from, run + 60);
                            String at = judge(export, run, Reducer.parse(reducer), Predicate.of(Predicate.Op.GTE, right));
                            String above = judge(export, run, Reducer.parse(reducer), Predicate.of(Predicate.Op.GT, right));
                            if (!at.equals("FAIL " + right) || !above.equals("PASS " + right)) {
                                wrong.append("run ").append(run).append(" s, ").append(tool).append(", a row every ")
                                        .append(spacing).append(" s from ").append(from).append(" s, ").append(reducer)
                                        .append(": ").append(at).append(", ").append(above).append('\n');
                            }
                        }
                    }
                }
            }
        }
        assertEquals("", wrong.toString());
    }

    /**
     * The whole table of the run's first minute: a steady 12 a minute reads 12 at every row, and 12 events at once read 12
     * at the rows of the 60 s from the row that holds them on, and 0 at every other - wherever in the run they happen,
     * whether the export begins before the run or with it, and in one that leaves out the periods with no event. Every
     * reducer is worked out here a second time, from those numbers.
     */
    @Test
    void aBurstLastsAMinuteAndASteadyCountIsSteadyWhereverTheExportBegins() throws Exception {
        String[] reducers = {"max", "min", "avg", "last", "p5", "p50", "p75", "p95", "slope", "held", "budget"};
        double[] steady = IntStream.range(-40, 260).mapToDouble(i -> 2.5 + 5 * i).toArray();
        StringBuilder wrong = new StringBuilder();
        int checked = 0;
        for (int burst : new int[] {0, 5, 25, 45, 65, 155}) {   // 0: the steady count
            for (int run : new int[] {60, 120, 300, 1200}) {
                for (int spacing : new int[] {10, 60}) {
                    for (int from : new int[] {-180, 0}) {
                        for (String tool : new String[] {"telegraf", "datadog", "cloudwatch", "datadog, no empty rows",
                                "cloudwatch, no empty rows"}) {
                            Export export = new Export(tool, burst == 0 ? steady : twelveAt(burst), spacing, from, run + 60);
                            // The row that holds the burst, and the ones less than a minute after it.
                            int holds = (burst + spacing - 1) / spacing * spacing;
                            TreeMap<Integer, Double> right = new TreeMap<>();
                            for (int t = 0; t <= run; t += spacing) {
                                if (export.has(t) && !(tool.equals("telegraf") && t == from)) {   // a total's first row
                                    right.put(t, burst == 0 || (t >= holds && t < holds + 60) ? 12.0 : 0.0);
                                }
                            }
                            String where = (burst == 0 ? "steady" : "burst at " + burst + " s") + ", run " + run + " s, "
                                    + tool + ", a row every " + spacing + " s from " + from + " s";
                            ServerMetricsPayload p = right.isEmpty() ? null : collect(export, run, config(export, null, null));
                            Map<Integer, Double> read = right.isEmpty() ? right : inTheRun(p, run);
                            if (!right.equals(read)) {
                                wrong.append(where).append(": ").append(read).append(", not ").append(right).append('\n');
                            }
                            for (String reducer : right.isEmpty() ? new String[0] : reducers) {
                                Double actual = ServerKpiEvaluator.judgedActual(config(export, null, null), p,
                                        p.getSeries().get(0), reducer(reducer), Across.MAX);
                                Double worked = workedOut(reducer, right, spacing);
                                checked++;
                                if (worked == null || actual == null ? worked != actual : Math.abs(worked - actual) > 1e-9) {
                                    wrong.append(where).append(", ").append(reducer).append(": ").append(actual)
                                            .append(", not ").append(worked).append('\n');
                                }
                            }
                        }
                    }
                }
            }
        }
        assertEquals("", wrong.toString());
        assertTrue(checked > 4000, "only " + checked + " numbers were checked");
    }

    /** Twelve events at once in a five-minute run, by hand: 6 of the 31 rows read 12, so 72 / 31, and none for 60 s. */
    @Test
    void aBurstInTheFirstMinuteIsJudgedAsOneLaterInTheRun() throws Exception {
        for (int burst : new int[] {5, 25, 45, 65, 155}) {
            for (String tool : new String[] {"telegraf", "datadog", "cloudwatch"}) {
                Export export = new Export(tool, twelveAt(burst), 10, -180, 360);
                Predicate above10 = Predicate.of(Predicate.Op.GT, 10);
                String where = tool + ", burst at " + burst + " s";
                assertEquals("FAIL 12.0", judge(export, 300, reducer("max"), above10), where);
                assertEquals("PASS 0.0", judge(export, 300, reducer("held"), above10), where);
                assertEquals("PASS 0.0", judge(export, 300, reducer("budget"), above10), where);
                assertEquals("PASS 0.0", judge(export, 300, reducer("p75"), above10), where);
                assertEquals("PASS 2.32258064516129", judge(export, 300, reducer("avg"), above10), where);
            }
        }
    }

    /** What a row far behind the first minute holds is no part of it: 1 event at 5 s, rows gone from 30 to 240 s, then 20. */
    @Test
    void aCountFromMuchLaterIsNoPartOfTheFirstMinute() throws Exception {
        double[] events = DoubleStream.concat(DoubleStream.of(5), DoubleStream.generate(() -> 245).limit(20)).toArray();
        for (String tool : new String[] {"datadog", "cloudwatch"}) {
            for (int from : new int[] {-180, 0}) {
                Export export = new Export(tool, events, 10, from, 360);
                export.gone = t -> t >= 30 && t <= 240;
                Map<Integer, Double> read = inTheRun(collect(export, 300, config(export, null, null)), 300);
                TreeMap<Integer, Double> right = new TreeMap<>(Map.of(0, 0.0, 10, 1.0, 20, 1.0));
                for (int t = 250; t <= 300; t += 10) {
                    right.put(t, 20.0);
                }
                assertEquals(right, read, tool + " from " + from + " s");
            }
        }
    }

    /**
     * Where the export doesn't hold the minute before the run, what that minute held can't be known. A row of the first
     * minute then reads the pace since the export began, but never less than what happened in the run up to it, and never
     * more than the first minute held; with the minute before, it reads what Prometheus reads, up to the same number.
     * Events at random, a plain count of them beside each row.
     */
    @Test
    void aRowOfTheFirstMinuteReadsNoLessThanTheRunHasSeenAndNoMoreThanThatMinuteHeld() throws Exception {
        java.util.Random random = new java.util.Random(700);
        StringBuilder wrong = new StringBuilder();
        for (int i = 0; i < 200; i++) {
            double[] events = random.doubles(1 + random.nextInt(40), -180, 300).map(Math::ceil).map(e -> e - 0.5).sorted().toArray();
            for (int from : new int[] {-180, 0}) {
                for (String tool : new String[] {"telegraf", "datadog", "cloudwatch"}) {
                    Export export = new Export(tool, events, 10, from, 360);
                    // The run's first row reaches back to 10 s before it, but for a total that begins with the run.
                    int begins = from == 0 && tool.equals("telegraf") ? 0 : -10;
                    int firstMinute = countAt(events, begins + 60) - countAt(events, begins);
                    for (Map.Entry<Integer, Double> e : inTheRun(collect(export, 300, config(export, null, null)), 300).entrySet()) {
                        int t = e.getKey();
                        int inTheRun = countAt(events, t) - countAt(events, Math.max(begins, t - 60));
                        int behind = countAt(events, t) - countAt(events, t - 60);
                        double read = e.getValue();
                        boolean right = t >= begins + 60 ? read == inTheRun
                                : from < 0 ? read == Math.min(behind, firstMinute)
                                : read >= inTheRun && read <= firstMinute;
                        if (!right) {
                            wrong.append(i).append(' ').append(tool).append(" from ").append(from).append(", row ").append(t)
                                    .append(": ").append(read).append("; in the run ").append(inTheRun).append(", behind it ")
                                    .append(behind).append(", the first minute ").append(firstMinute).append('\n');
                        }
                    }
                }
            }
        }
        assertEquals("", wrong.toString());
    }

    /**
     * What a file that begins with the run can't tell: whether the first of two events was one of a steady two a minute.
     * Its rows read 2 before the second has happened, and the file from before the run reads 1.
     */
    @Test
    void aFileThatBeginsWithTheRunReadsThePaceSinceItsFirstRow() throws Exception {
        double[] two = {5, 35};
        assertEquals(Map.of(0, 0.0, 10, 1.0, 20, 1.0, 30, 1.0, 40, 2.0, 50, 2.0, 60, 2.0),
                inTheRun(collect(new Export("telegraf", two, 10, -60, 120), 60, config(new Export("telegraf", two, 10, -60, 120), null, null)), 60));
        assertEquals(Map.of(10, 2.0, 20, 2.0, 30, 2.0, 40, 2.0, 50, 2.0, 60, 2.0),
                inTheRun(collect(new Export("telegraf", two, 10, 0, 120), 60, config(new Export("telegraf", two, 10, 0, 120), null, null)), 60));
        // The same in a file that leaves out the periods with no event: it begins at its first row.
        Export sparse = new Export("cloudwatch, no empty rows", two, 10, -180, 120);
        assertEquals(Map.of(10, 2.0, 40, 2.0), inTheRun(collect(sparse, 60, config(sparse, null, null)), 60));
        // One event, and no more than one, whatever the pace.
        Export one = new Export("telegraf", new double[] {35}, 10, 0, 120);
        assertEquals(Map.of(10, 0.0, 20, 0.0, 30, 0.0, 40, 1.0, 50, 1.0, 60, 1.0), inTheRun(collect(one, 60, config(one, null, null)), 60));
    }

    /**
     * An export that leaves out the periods with no event: the distance between two rows is the one between two events,
     * and not the export's period. Taken for it, one deadlock read 6 (a rate) and one OOM kill 0.2 (a sum). The right
     * number is a plain count of the events in the 60 s before each row.
     */
    @Test
    void aFileWithoutItsEmptyPeriodsCountsTheEventsAndNotTheirDistance() throws Exception {
        double[][] files = {
            {125}, {125, 305}, {125, 175, 305}, {125, 305, 340, 505},
            // As far from each other every time, as a job that runs by the clock.
            {125, 305, 485}, EVERY_MINUTE, {5, 305}, {185, 185, 185, 425},
            DoubleStream.concat(DoubleStream.of(twelveAt(5)), DoubleStream.of(twelveAt(185))).toArray(),
        };
        StringBuilder wrong = new StringBuilder();
        for (double[] events : files) {
            for (String tool : new String[] {"datadog, no empty rows", "cloudwatch, no empty rows"}) {
                for (int spacing : new int[] {10, 15, 20, 30, 60}) {
                    if (tool.startsWith("datadog") && Arrays.equals(events, EVERY_MINUTE) && spacing < 60) {
                        continue;   // aRateOfEventsAsFarApartReadsAsACoarserExport
                    }
                    for (String stepFrom : new String[] {ServerSource.STEP_GIVEN, null}) {
                        Export export = new Export(tool, events, spacing, -300, 660);
                        export.stepFrom = stepFrom;
                        wrong.append(notAPlainCount(export, 600, Arrays.toString(events)));
                    }
                }
            }
        }
        assertEquals("", wrong.toString());
    }

    /** The same with no step said: 15 s stands in, and a sum is the count of its period, however long that is. */
    @Test
    void aSumWithoutItsEmptyPeriodsAndNoStepSaidCountsTheEventsToo() throws Exception {
        StringBuilder wrong = new StringBuilder();
        for (double[] events : new double[][] {{125}, {125, 305}, {125, 170, 305}, {125, 305, 345, 505}, {185, 185, 185, 425}}) {
            for (int spacing : new int[] {10, 15, 20, 30, 60}) {
                if (events.length == 4 && events[1] == 305 && spacing == 60) {
                    continue;   // rows at 180, 360 and 540 s look like an export every 3 minutes: only --step can say otherwise
                }
                Export export = new Export("cloudwatch, no empty rows", events, spacing, -300, 660);
                export.step = ServerSource.DEFAULT_STEP_MILLIS;
                export.stepFrom = ServerSource.STEP_ASSUMED;
                wrong.append(notAPlainCount(export, 600, Arrays.toString(events)));
            }
        }
        assertEquals("", wrong.toString());
    }

    /**
     * How long a rate was held is not in the file where no step is said, so it is a guess. It must not be a short one: a
     * count read too low passes a run that should fail, and nobody sees it. Events at random, no rows for the empty periods.
     */
    @Test
    void aRateNobodySaidTheStepOfIsNeverReadTooLow() throws Exception {
        java.util.Random random = new java.util.Random(700);
        StringBuilder wrong = new StringBuilder();
        for (int i = 0; i < 100; i++) {
            double[] events = random.doubles(1 + random.nextInt(12), 0, 600).map(Math::ceil).map(e -> e - 0.5).sorted().toArray();
            for (int spacing : new int[] {10, 15, 20, 30, 60}) {
                for (Object[] step : UNSAID) {
                    Export export = new Export("datadog, no empty rows", events, spacing, -300, 660);
                    export.stepFrom = (String) step[0];
                    export.step = (Long) step[1];
                    inTheRun(collect(export, 660, config(export, null, null)), 660).forEach((t, read) -> {
                        int right = countAt(events, t) - countAt(events, t - 60);
                        if (read < right) {
                            wrong.append("a row every ").append(spacing).append(" s, step ").append(step[1]).append(' ').append(step[0])
                                    .append(", row ").append(t).append(": ").append(read).append(", not ").append(right).append('\n');
                        }
                    });
                }
            }
        }
        assertEquals("", wrong.toString());
    }

    /**
     * What a rate without its empty rows can't tell from a coarser export, --step or not: events of which half are as far
     * apart, up to a minute. Read as the coarser export it is a false alarm; read the other way, a steady count would pass
     * unseen. With its empty rows as 0 it is a plain count.
     */
    @Test
    void aRateOfEventsAsFarApartReadsAsACoarserExport() throws Exception {
        Predicate moreThanOne = Predicate.of(Predicate.Op.GT, 1);
        assertEquals("FAIL 6.0", judge(new Export("datadog, no empty rows", EVERY_MINUTE, 10, -300, 660), 600, reducer("max"), moreThanOne));
        // 40, 160, 40 and 180 s apart, 2 in a minute at the most: a row is 0.1/s for 40 s, and the minute to 90 s holds the
        // 4 of its last row and half of the 4 before.
        double[] atRandom = {45, 85, 245, 285, 465};
        assertEquals("FAIL 6.0", judge(new Export("datadog, no empty rows", atRandom, 10, -300, 660), 600, reducer("max"), moreThanOne));
        assertEquals("FAIL 2.0", judge(new Export("datadog", atRandom, 10, -300, 660), 600, reducer("max"), moreThanOne));
        assertEquals("PASS 1.0", judge(new Export("datadog", EVERY_MINUTE, 10, -300, 660), 600, reducer("max"), moreThanOne));
        assertEquals("PASS 1.0", judge(new Export("cloudwatch, no empty rows", EVERY_MINUTE, 10, -300, 660), 600, reducer("max"), moreThanOne));
    }

    /**
     * A steady 12 a minute, a row a minute and never 0, reads 12 whatever is said of the step: one shorter than the rows'
     * distance, one read from another series, and blank cells between the rows, as Grafana's wide file has them for another
     * column every 10 seconds. A rate taken to be held for that short a time read 2, and "more than 10" passed.
     */
    @Test
    void aSteadyCountIsNotReadTooLowByAShorterStepOrBlankCells() throws Exception {
        double[] steady = IntStream.range(-80, 140).mapToDouble(i -> 2.5 + 5 * i).toArray();
        StringBuilder wrong = new StringBuilder();
        for (String tool : new String[] {"datadog", "cloudwatch"}) {
            for (int blankFrom : new int[] {-1, 0, 30}) {   // -1: none; 30: the other column at half past the minute
                for (Object[] step : new Object[][] {{ServerSource.STEP_GIVEN, 60_000L}, {ServerSource.STEP_GIVEN, 30_000L},
                        {ServerSource.STEP_GIVEN, 20_000L}, {ServerSource.STEP_GIVEN, 15_000L}, {ServerSource.STEP_GIVEN, 10_000L},
                        {ServerSource.STEP_MEASURED, 60_000L}, {ServerSource.STEP_MEASURED, 10_000L},
                        {ServerSource.STEP_ASSUMED, 15_000L}}) {
                    for (int run : new int[] {60, 600}) {
                        boolean twoRows = run == 60;
                        if (twoRows && ServerSource.STEP_GIVEN.equals(step[0]) && !step[1].equals(60_000L)) {
                            continue;   // two rows keep no distance, and the tester's word is all there is
                        }
                        Export export = new Export(tool, steady, 60, twoRows ? 0 : -60, run);
                        export.stepFrom = (String) step[0];
                        export.step = (Long) step[1];
                        export.blankFrom = blankFrom;
                        String read = judge(export, run, reducer("max"), Predicate.of(Predicate.Op.GT, 10))
                                + ", " + judge(export, run, reducer("min"), Predicate.of(Predicate.Op.GTE, 12))
                                + ", " + judge(export, run, reducer("max"), Predicate.of(Predicate.Op.GT, 12));
                        if (!read.equals("FAIL 12.0, FAIL 12.0, PASS 12.0")) {
                            wrong.append(tool).append(", run ").append(run).append(" s, step ").append(step[1]).append(' ').append(step[0])
                                    .append(blankFrom < 0 ? "" : ", blank cells from " + blankFrom + " s").append(": ").append(read).append('\n');
                        }
                    }
                }
            }
        }
        assertEquals("", wrong.toString());
    }

    /** One or two rows are all a short run's file may hold, also with a row every 2 or 5 minutes: a rate is held all that time. */
    @Test
    void aRateOfOneOrTwoRowsReadsItsPaceWhereNoStepIsSaid() throws Exception {
        double[] steady = IntStream.range(-140, 140).mapToDouble(i -> 2.5 + 5 * i).toArray();
        for (int spacing : new int[] {60, 120, 300}) {
            for (Object[] step : UNSAID) {
                for (int rows = 1; rows <= 2; rows++) {
                    Export export = new Export("datadog", steady, spacing, 0, spacing * (rows - 1));
                    export.stepFrom = (String) step[0];
                    export.step = (Long) step[1];
                    assertEquals("PASS 12.0", judge(export, 300, reducer("min"), Predicate.of(Predicate.Op.GT, 12)),
                            rows + " rows every " + spacing + " s, step " + step[1] + " " + step[0]);
                }
            }
        }
    }

    /** A single 0 shows no period: two OOM kills, 5 minutes apart, and the 0 the tool sent once. */
    @Test
    void aSingleEmptyRowDoesNotTakeTheStepsWordAway() throws Exception {
        for (String tool : new String[] {"datadog, no empty rows", "cloudwatch, no empty rows"}) {
            for (int spacing : new int[] {10, 60}) {
                Export export = new Export(tool, new double[] {175, 475}, spacing, -300, 660);
                IntPredicate gone = export.gone;
                export.gone = t -> t != 600 && gone.test(t);
                export.stepFrom = ServerSource.STEP_GIVEN;
                assertEquals("FAIL 1.0", judge(export, 600, reducer("max"), Predicate.of(Predicate.Op.GTE, 1)), tool + spacing);
                assertEquals("PASS 1.0", judge(export, 600, reducer("max"), Predicate.of(Predicate.Op.GT, 1)), tool + spacing);
            }
        }
    }

    /**
     * A file with every row in it reads a plain count at every row, whatever is known of its step: said, read from the
     * rows, not said (15 s), or said wrongly: up to a minute, and beyond it where a row of 0 shows that the file writes its
     * empty periods.
     */
    @Test
    void aFileWithEveryRowReadsAPlainCountWhateverTheStep() throws Exception {
        java.util.Random random = new java.util.Random(829);
        double[][] files = {
            {}, {5}, {25, 45}, {58}, {125}, {290}, {-15, 45}, {-15}, twelveAt(5), twelveAt(45), twelveAt(155),
            IntStream.range(-80, 80).mapToDouble(i -> 2.5 + 5 * i).toArray(),     // a steady 12 a minute
            IntStream.range(-300, 0).mapToDouble(i -> 0.5 + i).toArray(),         // 60 a minute, up to the run
            IntStream.range(0, 100).mapToDouble(i -> 30.5 + i).toArray(),
            random.doubles(30, -300, 360).map(Math::ceil).map(e -> e - 0.5).toArray(),
            random.doubles(200, -300, 360).map(Math::ceil).map(e -> e - 0.5).toArray(),
        };
        StringBuilder wrong = new StringBuilder();
        int checked = 0;
        for (double[] events : files) {
            for (int run : new int[] {60, 300}) {
                for (int spacing : new int[] {5, 10, 15, 30, 60, 120}) {
                    for (String tool : new String[] {"telegraf", "datadog", "cloudwatch"}) {
                        Object[][] steps = {{ServerSource.STEP_GIVEN, spacing * 1000L}, {ServerSource.STEP_MEASURED, spacing * 1000L},
                                {ServerSource.STEP_ASSUMED, 15_000L}, {ServerSource.STEP_GIVEN, 5_000L}, {ServerSource.STEP_MEASURED, 5_000L}};
                        for (Object[] step : steps) {
                            Export export = new Export(tool, events, spacing, -360, run + 60);
                            export.stepFrom = (String) step[0];
                            export.step = (Long) step[1];
                            boolean anEmptyRow = IntStream.rangeClosed(-360 / spacing, (run + 60) / spacing)
                                    .anyMatch(i -> countAt(events, i * spacing) == countAt(events, (i - 1) * spacing));
                            if (spacing <= 60 || !export.stepFrom.equals(ServerSource.STEP_GIVEN) || export.step == spacing * 1000L
                                    || anEmptyRow) {
                                wrong.append(notAPlainCount(export, run, Arrays.toString(events)));
                                checked++;
                            }
                        }
                    }
                }
            }
        }
        assertEquals("", wrong.toString());
        assertTrue(checked > 2000, "only " + checked + " files were checked");
    }

    /** Two rows are all a short run's file may hold: with no step said, their distance is the period, up to a minute. */
    @Test
    void twoRowsAMinuteApartAreNeighboursWhereNoStepIsSaid() throws Exception {
        double[] steady = IntStream.range(-40, 260).mapToDouble(i -> 2.5 + 5 * i).toArray();
        for (String tool : new String[] {"datadog", "cloudwatch"}) {
            for (int spacing : new int[] {30, 60}) {
                Export export = new Export(tool, steady, spacing, 0, spacing);
                export.step = ServerSource.DEFAULT_STEP_MILLIS;
                export.stepFrom = ServerSource.STEP_ASSUMED;
                assertEquals(Map.of(0, 12.0, spacing, 12.0), inTheRun(collect(export, 60, config(export, null, null)), 60),
                        tool + ", a row every " + spacing + " s");
            }
        }
    }

    /**
     * A tool stamps a row when it reads the value, so rows every 10 s are some milliseconds more or less apart, or a
     * second where it stamps whole seconds. The minute is then six rows still, and no sliver of a seventh.
     */
    @Test
    void rowsALittleOffTheirTimeCountWholeEvents() throws Exception {
        java.util.Random random = new java.util.Random(700);
        StringBuilder wrong = new StringBuilder();
        for (int i = 0; i < 100; i++) {
            int second = random.nextInt(6) * 10;
            for (String tool : new String[] {"telegraf", "datadog", "cloudwatch"}) {
                for (int most : new int[] {4, 90, 1000}) {
                    // One slow query a minute, by the clock, in the middle of a row; and two a row, a steady 12 a minute.
                    double[] job = IntStream.range(-5, 7).mapToDouble(m -> 60 * m + second + 5).toArray();
                    double[] steady = IntStream.range(-60, 84).mapToDouble(m -> 5 * m + 2.5).toArray();
                    for (double[] events : new double[][] {job, steady}) {
                        for (int from : new int[] {-180, 0}) {
                            Export export = new Export(tool, events, 10, from, 360);
                            java.util.Random off = new java.util.Random(i);
                            Map<Integer, Integer> offs = new TreeMap<>();
                            // Not the file's first row: how long its rate was held is nowhere in the file.
                            export.off = t -> t <= export.from ? 0 : offs.computeIfAbsent(t, k -> most == 1000 ? 1000 * off.nextInt(2)
                                    : off.nextInt(2 * most + 1) - most);
                            double right = events == job ? 1 : 12;
                            String at = judge(export, 300, reducer("max"), Predicate.of(Predicate.Op.GTE, right));
                            String above = judge(export, 300, reducer("max"), Predicate.of(Predicate.Op.GT, right));
                            if (!at.equals("FAIL " + right) || !above.equals("PASS " + right)) {
                                wrong.append(tool).append(" from ").append(from).append(", up to ").append(most).append(" ms off, ")
                                        .append(events == job ? "one a minute at " + (second + 5) + " s" : "steady 12").append(": ")
                                        .append(at).append(", ").append(above).append('\n');
                            }
                        }
                    }
                }
            }
        }
        assertEquals("", wrong.toString());
    }

    /** What the export's rows read other than a plain count of the events, "" when they are right. */
    private String notAPlainCount(Export export, int run, String events) throws Exception {
        TreeMap<Integer, Double> right = new TreeMap<>();
        boolean sparse = export.tool.endsWith("no empty rows");
        int firstRow = 0;
        while (firstRow <= run && !export.has(firstRow)) {
            firstRow += export.spacing;
        }
        // The first minute begins with the run's first row, which reaches back to the row before it.
        int begins = firstRow - export.spacing;
        for (int t = 0; t <= run; t += export.spacing) {
            if (!export.has(t)) {
                continue;
            }
            if (export.spacing > 60) {   // the average minute of the row
                right.put(t, (countAt(export.events, t) - countAt(export.events, t - export.spacing)) * 60.0 / export.spacing);
                continue;
            }
            int behind = countAt(export.events, t) - countAt(export.events, t - 60);
            int firstMinute = countAt(export.events, Math.min(begins + 60, run / export.spacing * export.spacing))
                    - countAt(export.events, begins);
            right.put(t, (double) (t >= begins + 60 ? countAt(export.events, t) - countAt(export.events, Math.max(begins, t - 60))
                    : sparse ? firstMinute : Math.min(behind, firstMinute)));
        }
        Map<Integer, Double> read = right.isEmpty() ? right : inTheRun(collect(export, run, config(export, null, null)), run);
        return right.equals(read) ? "" : export.tool + ", a row every " + export.spacing + " s, step "
                + export.step / 1000 + " s " + export.stepFrom + ", run " + run + " s, events at " + events + ": " + read + ", not " + right + "\n";
    }

    private static double[] twelveAt(int second) {
        return DoubleStream.generate(() -> second).limit(12).toArray();
    }

    private static Reducer reducer(String name) {
        switch (name) {
            case "held": return Reducer.parse("max").over(Reducer.Over.sustainedFor(60_000));
            case "budget": return Reducer.parse("max").over(Reducer.Over.breachBudget(0.25));
            default: return Reducer.parse(name);
        }
    }

    /** The reducer's number from the rows' right ones, the plain way; null where there is none. */
    private static Double workedOut(String reducer, TreeMap<Integer, Double> rows, int spacing) {
        double[] sorted = rows.values().stream().mapToDouble(v -> v).sorted().toArray();
        int n = sorted.length;
        switch (reducer) {
            case "max": return sorted[n - 1];
            case "min": return sorted[0];
            case "avg": return DoubleStream.of(sorted).sum() / n;
            case "last": return rows.lastEntry().getValue();
            case "budget": return sorted[n - 1 - n / 4];
            case "slope": {
                double t = rows.keySet().stream().mapToDouble(k -> k / 60.0).sum() / n;
                double v = DoubleStream.of(sorted).sum() / n;
                double up = 0;
                double across = 0;
                for (Map.Entry<Integer, Double> r : rows.entrySet()) {
                    up += (r.getKey() / 60.0 - t) * (r.getValue() - v);
                    across += Math.pow(r.getKey() / 60.0 - t, 2);
                }
                return n < 2 ? null : (Double) (up / across);
            }
            case "held": {
                if (spacing >= 60) {
                    return sorted[n - 1];   // no longer than a row: the maximum
                }
                Double held = null;
                for (int start : rows.keySet()) {
                    Map<Integer, Double> minute = rows.subMap(start, true, start + 60, true);
                    if (minute.containsKey(start + 60)) {
                        double low = minute.values().stream().mapToDouble(v -> v).min().getAsDouble();
                        held = held == null ? low : Math.max(held, low);
                    }
                }
                return held;
            }
            default:   // pN, JMeter's rank: N % of the rows, rounded
                return sorted[(int) Math.max(1, Math.round(n * Integer.parseInt(reducer.substring(1)) / 100.0)) - 1];
        }
    }

    /** The series' points inside the run: seconds after its start, and the number. */
    private static TreeMap<Integer, Double> inTheRun(ServerMetricsPayload payload, int run) {
        TreeMap<Integer, Double> points = new TreeMap<>();
        for (ServerMetricsPayload.InstanceRecord instance : payload.getSeries().get(0).getInstances()) {
            for (ServerMetricsPayload.Point p : instance.getPoints()) {
                int t = (int) Math.round((p.getTs() - START) / 1000.0);
                if (t >= 0 && t <= run) {
                    points.put(t, p.getValue());
                }
            }
        }
        return points;
    }

    /** Each event of the first minute counts once, wherever its rows lie against the run's start and its end. */
    @Test
    void anEventInTheFirstMinuteCountsOnce() throws Exception {
        StringBuilder wrong = new StringBuilder();
        for (int run : new int[] {45, 60, 300}) {
            for (int spacing : new int[] {10, 15, 25}) {
                for (int from : new int[] {-180, -177, 0, 3}) {
                    for (String tool : new String[] {"telegraf", "datadog", "cloudwatch"}) {
                        for (double event : new double[] {5.5, 20.5, 29.5}) {
                            String read = judge(new Export(tool, new double[] {event}, spacing, from, run + 60), run,
                                    Reducer.parse("max"), Predicate.of(Predicate.Op.GT, 0));
                            // In a row of the run, and for a raw total not in what its first row begins with.
                            int lastRow = from + (run - from) / spacing * spacing;
                            boolean seen = event <= lastRow && (event > from || !tool.equals("telegraf"));
                            if (!read.equals(seen ? "FAIL 1.0" : "PASS 0.0")) {
                                wrong.append("run ").append(run).append(" s, ").append(tool).append(", a row every ")
                                        .append(spacing).append(" s from ").append(from).append(" s, event at ")
                                        .append(event).append(": ").append(read).append('\n');
                            }
                        }
                    }
                }
            }
        }
        assertEquals("", wrong.toString());
        // What happens after the run is not in it, also when the run is over before its first minute is.
        assertEquals("PASS 0.0", judge(new Export("telegraf", new double[] {48.5}, 10, 0, 120), 45,
                Reducer.parse("max"), Predicate.of(Predicate.Op.GT, 0)));
    }

    /** One tool's file: its rows' spacing, and the seconds after the run's start of the first and the last of them. */
    private static final class Export {
        private final String tool;
        private final double[] events;
        private final int spacing;
        private final int from;
        private final int to;
        private IntPredicate gone;   // the rows the file has not
        private long step;           // the source's, and who said it
        private String stepFrom;
        private IntUnaryOperator off = t -> 0;   // how many ms a row lies off its time
        private int blankFrom = -1;              // blank cells every 10 or 60 s, for another column's rows; -1: none

        Export(String tool, double[] events, int spacing, int from, int to) {
            this.tool = tool;
            this.events = events;
            this.spacing = spacing;
            this.from = from;
            this.to = to;
            this.step = spacing * 1000L;
            this.gone = t -> tool.endsWith("no empty rows") && countAt(events, t) == countAt(events, t - spacing);
        }

        boolean has(int t) {
            return t >= from && t <= to && !gone.test(t);
        }

        String tool() {
            return tool.replace(", no empty rows", "");
        }
    }

    private static int countAt(double[] events, double second) {
        return (int) DoubleStream.of(events).filter(e -> e <= second).count();
    }

    private static int mostInAMinute(double[] events, int spacing) {
        int most = 0;
        for (int t = 0; t <= RUN; t += spacing) {
            for (int back = spacing; back <= 60; back += spacing) {
                most = Math.max(most, countAt(events, t) - countAt(events, t - back));
            }
        }
        return most;
    }

    /** The catalogue's own reducer over a run of {@link #RUN} seconds, the export holding the minute before it. */
    private String judge(String tool, double[] events, int spacing, Predicate fail) throws Exception {
        return judge(new Export(tool, events, spacing, -Math.max(60, spacing), RUN), RUN,
                CsvSourceTest.shop().type("shop").metric("requests").reducer(), fail);
    }

    /** The verdict and the number of the catalogue's per-minute "requests", read from this tool's export. */
    private String judge(Export export, int run, Reducer reducer, Predicate fail) throws Exception {
        ServerMetricsConfig config = config(export, reducer, fail);
        KpiResult r = new ServerKpiEvaluator().evaluate(config, collect(export, run, config), null).get(0);
        return (r.status() == AssertionStatus.NOT_JUDGED ? String.valueOf(r.notJudgedDetail()) : r.status()) + " " + r.actual();
    }

    private ServerMetricsConfig config(Export export, Reducer reducer, Predicate fail) throws Exception {
        CatalogueMetric m = CsvSourceTest.shop().type("shop").metric("requests");
        return ServerMetricsConfig.builder()
                .source(ServerSource.csv(ServerSource.COLLECTION_ID, dir.resolve("export.csv").toString(),
                        export.step, 0, export.tool()).withStepFrom(export.stepFrom))
                .gate(ServerGate.component("web", null, "shop", null))
                .kpi(ServerKpi.builder(ServerSource.COLLECTION_ID, m.identity(null)).id("requests").metric(m.name())
                        .unit(m.unit()).reducer(reducer == null ? m.reducer() : reducer).gate("web")
                        .fail(fail == null ? Predicate.of(Predicate.Op.GT, 0) : fail).build())
                .build();
    }

    private ServerMetricsPayload collect(Export export, int run, ServerMetricsConfig config) throws Exception {
        StringBuilder rows = new StringBuilder("time,component,metric,instance,value\n");
        for (int t = export.from; t <= export.to; t += export.spacing) {
            if (!export.has(t)) {
                continue;
            }
            long at = t * 1000L + export.off.applyAsInt(t);
            long before = (t - export.spacing) * 1000L + export.off.applyAsInt(t - export.spacing);
            int grown = countAt(export.events, at / 1000.0) - countAt(export.events, before / 1000.0);
            rows.append(START + at).append(",web,");
            switch (export.tool()) {
                case "telegraf":     // a raw total
                    rows.append("shop_requests_total,,").append(3 + countAt(export.events, at / 1000.0));
                    break;
                case "datadog":      // a rate per second
                    rows.append("shop.requests,,").append(grown * 1000.0 / (at - before));
                    break;
                default:             // a sum per period
                    rows.append("Requests,,").append(grown);
            }
            rows.append('\n');
        }
        for (int t = export.blankFrom; export.blankFrom >= 0 && t <= export.to; t += export.blankFrom == 0 ? 10 : 60) {
            if (t % export.spacing != 0) {
                rows.append(START + t * 1000L).append(",web,").append(export.tool().equals("datadog") ? "shop.requests" : "Requests")
                        .append(",,\n");
            }
        }
        Files.writeString(dir.resolve("export.csv"), rows);
        Map<ServerSource.Type, SeriesSource> readers = new EnumMap<>(ServerSource.Type.class);
        readers.put(ServerSource.Type.CSV, new CsvSource());
        return new Collector(readers, Collections.emptyMap(), CsvSourceTest.shop())
                .collect(config, null, new Collector.Run("abcdef0123456789", "Checkout",
                        new ServerMetricsPayload.Window(START, START + run * 1000L, null)), "now");
    }
}
