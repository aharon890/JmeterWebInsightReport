package com.jmeterwebinsightreport.core.servermetrics.collect;

import com.jmeterwebinsightreport.core.servermetrics.ServerSource;
import com.jmeterwebinsightreport.core.servermetrics.catalogue.ToolName;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code wir-collect --csv FILE --from TOOL}: how one tool's number becomes the catalogue's, per
 * {@link ToolName.Kind} and scale. Every expected number is exact - the rows are chosen so that no
 * division rounds - and compared with {@code ==}, never a tolerance.
 */
class ConversionTest {

    private static final long STEP = 15_000;

    /** timestamp, value, timestamp, value...; a null value is a gap, as CsvSource indexes one. */
    private static TreeMap<Long, Double> rows(Object... pairs) {
        TreeMap<Long, Double> out = new TreeMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            out.put(((Number) pairs[i]).longValue(), pairs[i + 1] == null ? null : ((Number) pairs[i + 1]).doubleValue());
        }
        return out;
    }

    private static Map<Long, Double> convert(TreeMap<Long, Double> rows, ToolName.Kind kind, double scale) {
        return Conversion.toCatalogueUnit(rows, kind, scale, STEP, null);
    }

    @Test
    void aGaugeIsItsValueTimesTheScale() {
        // A 0-1 fraction the catalogue reads as %: scale 100.
        assertEquals(rows(0, 50, 15_000, 25), convert(rows(0, 0.5, 15_000, 0.25), ToolName.Kind.GAUGE, 100));
        assertEquals(rows(0, 0.5, 15_000, 0.25), convert(rows(0, 0.5, 15_000, 0.25), ToolName.Kind.GAUGE, 1));
        // A gap is no point, never a zero.
        assertEquals(rows(0, 50, 30_000, 75), convert(rows(0, 0.5, 15_000, null, 30_000, 0.75), ToolName.Kind.GAUGE, 100));
    }

    @Test
    void aRateIsAlreadyPerSecondAndIsOnlyScaled() {
        assertEquals(rows(0, 120, 15_000, 180), convert(rows(0, 2, 15_000, 3), ToolName.Kind.RATE, 60));
        assertEquals(rows(0, 2, 15_000, 3), convert(rows(0, 2, 15_000, 3), ToolName.Kind.RATE, 1));
    }

    @Test
    void aCounterIsARatePerSecondBetweenConsecutiveValuesStampedAtTheLaterOne() {
        // 100 -> 130 -> 160 over 15 s each: 2 per second, twice. The first value has nothing
        // before it and gives no point.
        assertEquals(rows(15_000, 2, 30_000, 2), convert(rows(0, 100, 15_000, 130, 30_000, 160), ToolName.Kind.COUNTER, 1));
        // A single value is no rate at all.
        assertTrue(convert(rows(0, 100), ToolName.Kind.COUNTER, 1).isEmpty());
    }

    @Test
    void aCounterThatGoesDownWasResetAndCountsFromZero() {
        // 130 -> 15: a restart. Not -115 / 15 s: the 15 counted since the reset, over 15 s.
        assertEquals(rows(15_000, 2, 30_000, 1), convert(rows(0, 100, 15_000, 130, 30_000, 15), ToolName.Kind.COUNTER, 1));
        // Equal is not a reset: nothing happened, a rate of 0.
        assertEquals(rows(15_000, 0), convert(rows(0, 100, 15_000, 100), ToolName.Kind.COUNTER, 1));
    }

    @Test
    void aCounterSkipsAGapAndDiffersFromTheLastValueBeforeIt() {
        // 100, a gap, 160: 60 over the 30 s since the last value, stamped at 30 s. The gap's own
        // timestamp gives no point.
        assertEquals(rows(30_000, 2), convert(rows(0, 100, 15_000, null, 30_000, 160), ToolName.Kind.COUNTER, 1));
        // A leading gap is skipped too: the first VALUE is the one with nothing before it.
        assertEquals(rows(30_000, 2), convert(rows(0, null, 15_000, 100, 30_000, 130), ToolName.Kind.COUNTER, 1));
    }

    private static Map<Long, Double> minute(TreeMap<Long, Double> rows, ToolName.Kind kind, long runStart) {
        return Conversion.countInTheMinute(rows, kind, 60, STEP, null, runStart, Long.MAX_VALUE);
    }

    /** F-700: a count per minute is what the last minute of rows holds, not one row's growth multiplied up. */
    @Test
    void aCountPerMinuteIsTheCountOfTheRowsInTheLastMinute() {
        TreeMap<Long, Double> total = rows(0, 3, 20_000, 4, 40_000, 4, 60_000, 6, 80_000, 6, 100_000, 6, 120_000, 6);
        // The minute from 0 to 60 s holds 3. Its rows read the pace since the export began, up to that: 1 in 20 s is 3 a
        // minute, 1 in 40 s is 1.5.
        Map<Long, Double> counted = rows(20_000, 3, 40_000, 1.5, 60_000, 3, 80_000, 2, 100_000, 2, 120_000, 0);
        assertEquals(counted, minute(total, ToolName.Kind.COUNTER, 0));
        // The same events as a sum per period and as a rate per second: 2 in 20 s is 0.1.
        assertEquals(counted, minute(rows(20_000, 1, 40_000, 0, 60_000, 2, 80_000, 0, 100_000, 0, 120_000, 0),
                ToolName.Kind.SUM_PER_PERIOD, 0));
        assertEquals(counted, minute(rows(20_000, 0.05, 40_000, 0, 60_000, 0.1, 80_000, 0, 100_000, 0, 120_000, 0),
                ToolName.Kind.RATE, 0));
        // The run starts at 60 s: its rows leave out what ended before it.
        assertEquals(rows(20_000, 1, 40_000, 1, 60_000, 2, 80_000, 2, 100_000, 2, 120_000, 0),
                minute(total, ToolName.Kind.COUNTER, 60_000));
    }

    /** The first minute's rows read the minute, not a climb from 0: a steady count is steady from its first row on. */
    @Test
    void theRowsOfTheFirstMinuteReadNoMoreThanItHolds() {
        TreeMap<Long, Double> steady = new TreeMap<>();
        for (int s = -100; s <= 100; s += 20) {
            steady.put(s * 1000L, 500.0 + s / 5);   // 4 in every 20 s
        }
        Map<Long, Double> inTheRun = new TreeMap<>(minute(steady, ToolName.Kind.COUNTER, 0)).tailMap(0L);
        assertEquals(rows(0, 12, 20_000, 12, 40_000, 12, 60_000, 12, 80_000, 12, 100_000, 12), inTheRun);
        // An instance that starts later: its own first minute.
        assertEquals(rows(520_000, 12, 540_000, 12, 560_000, 12, 580_000, 12),
                minute(rows(500_000, 0, 520_000, 4, 540_000, 8, 560_000, 12, 580_000, 16), ToolName.Kind.COUNTER, 0));
        // An event the minute has moved past when it is whole still counts: the row at 0 s reaches back to -25 s.
        assertEquals(rows(0, 1, 25_000, 1, 50_000, 0.4, 75_000, 0),
                minute(rows(-25_000, 0, 0, 1, 25_000, 1, 50_000, 1, 75_000, 1), ToolName.Kind.COUNTER, 0));
        // A run of 30 s: no more than it held, and nothing of what came after it. 1 in the first 15 s is 4 a minute.
        assertEquals(rows(0, 4, 15_000, 6, 30_000, 6, 45_000, 12, 60_000, 62),
                Conversion.countInTheMinute(rows(-15_000, 0, 0, 1, 15_000, 3, 30_000, 6, 45_000, 12, 60_000, 63),
                        ToolName.Kind.COUNTER, 60, STEP, null, 0, 30_000));
    }

    @Test
    void aRowThatReachesBackPastTheMinuteGivesItsPartOfIt() {
        // 10 in every 25 s is 24 a minute: the rows at 100, 75 and a part (10 of 25 s) of the one at 50.
        assertEquals(rows(25_000, 24, 50_000, 24, 75_000, 24, 100_000, 24),
                minute(rows(0, 0, 25_000, 10, 50_000, 20, 75_000, 30, 100_000, 40), ToolName.Kind.COUNTER, 0));
        // Rows 5 minutes apart: the average minute of each, as a rate times 60 is.
        assertEquals(rows(300_000, 2.4, 600_000, 0),
                minute(rows(0, 0, 300_000, 12, 600_000, 12), ToolName.Kind.COUNTER, 0));
        assertEquals(rows(0, 120, 300_000, 60, 600_000, 0),
                minute(rows(0, 600, 300_000, 300, 600_000, 0), ToolName.Kind.SUM_PER_PERIOD, 0));
        assertEquals(rows(0, 120, 300_000, 60, 600_000, 0),
                minute(rows(0, 2, 300_000, 1, 600_000, 0), ToolName.Kind.RATE, 0));
    }

    @Test
    void aResetAndAGapAreCountedInAMinuteAsInARate() {
        // 130 -> 15 is a restart: 15 since. A gap gives no row, and the next value holds its growth.
        assertEquals(rows(15_000, 45, 30_000, 45), minute(rows(0, 100, 15_000, 130, 30_000, 15), ToolName.Kind.COUNTER, 0));
        assertEquals(rows(30_000, 61, 45_000, 61),
                minute(rows(0, 100, 15_000, null, 30_000, 160, 45_000, 161), ToolName.Kind.COUNTER, 0));
        // A rate says nothing about a hole: one period of it counts, not the hole's length.
        assertEquals(rows(0, 30, 15_000, 30, 60_000, 30), minute(rows(0, 1, 15_000, 1, 60_000, 1), ToolName.Kind.RATE, 0));
        assertTrue(minute(rows(0, 100), ToolName.Kind.COUNTER, 0).isEmpty());
        // One row has no spacing: the step (15 s) stands in.
        assertEquals(rows(1_000, 30), minute(rows(1_000, 30), ToolName.Kind.SUM_PER_PERIOD, 0));
        assertEquals(rows(1_000, 30), minute(rows(1_000, 2), ToolName.Kind.RATE, 0));
    }

    @Test
    void aSumPerPeriodIsDividedByTheInstancesMostCommonSpacing() {
        // CloudWatch at 5 minutes, one period missing from the export: spacings 300, 300, 600 s,
        // so the period is 300 s. 600 per period is 2 per second.
        assertEquals(rows(0, 2, 300_000, 1, 600_000, 4, 1_200_000, 0.5),
                convert(rows(0, 600, 300_000, 300, 600_000, 1200, 1_200_000, 150), ToolName.Kind.SUM_PER_PERIOD, 1));
    }

    @Test
    void aSumPerPeriodTieIsTheSmallerSpacing() {
        // Spacings 60 s and 120 s, once each: 60 s. 120 per 60 s is 2 per second.
        TreeMap<Long, Double> tie = rows(0, 120, 60_000, 60, 180_000, 240);
        assertEquals(rows(0, 2, 60_000, 1, 180_000, 4), Conversion.toCatalogueUnit(tie, ToolName.Kind.SUM_PER_PERIOD, 1,
                STEP, ServerSource.STEP_ASSUMED));
        // Rows that keep no spacing don't tell the period; a step somebody said does.
        assertEquals(rows(0, 4, 60_000, 2, 180_000, 8), Conversion.toCatalogueUnit(tie, ToolName.Kind.SUM_PER_PERIOD, 1,
                30_000, ServerSource.STEP_GIVEN));
    }

    /** F-700: the period is what the rows show, and the step where they show only how far apart the events were. */
    @Test
    void thePeriodIsTheRowsOwnOrTheStep() {
        String given = ServerSource.STEP_GIVEN;
        String measured = ServerSource.STEP_MEASURED;
        String assumed = ServerSource.STEP_ASSUMED;
        // One spacing at least twice and in at least half of the gaps: whatever the step says.
        TreeMap<Long, Double> kept = rows(0, 1, 20_000, 1, 40_000, 1, 90_000, 1);
        assertPeriods(20_000, 10_000, 20_000, kept, given, 10_000);
        assertPeriods(20_000, 20_000, 20_000, kept, given, 15_000);
        assertPeriods(20_000, 20_000, 20_000, kept, assumed, 15_000);
        assertPeriods(20_000, 20_000, 20_000, kept, measured, 10_000);
        // Two rows 3 minutes apart, and three that keep no spacing: the step the tester gave.
        TreeMap<Long, Double> two = rows(0, 1, 180_000, 1);
        TreeMap<Long, Double> three = rows(0, 1, 50_000, 1, 180_000, 1);
        for (String from : new String[] {given, null}) {
            assertPeriods(10_000, 10_000, 10_000, two, from, 10_000);
            assertPeriods(10_000, 10_000, 10_000, three, from, 10_000);
        }
        // Nobody said it: a rate and a sum per second take the rows' word still, a sum's count no more than a minute of it.
        assertPeriods(180_000, 15_000, 180_000, two, assumed, 15_000);
        assertPeriods(50_000, 15_000, 50_000, three, assumed, 15_000);
        assertPeriods(60_000, 60_000, 60_000, rows(0, 1, 60_000, 1), assumed, 15_000);
        assertPeriods(60_000, 60_000, 60_000, rows(0, 1, 60_000, 1), null, 0);
        assertPeriods(59_990, 59_990, 59_990, rows(0, 1, 59_990, 1, 120_001, 1), assumed, 15_000);
        // Read from another series: no word on this rate, which must not read too low.
        assertPeriods(180_000, 10_000, 10_000, two, measured, 10_000);
        assertPeriods(50_000, 10_000, 10_000, three, measured, 10_000);
        assertPeriods(10_000, 10_000, 10_004, rows(0, 1, 10_004, 1, 20_008, 0), given, 10_000);
        // One row alone: the step the tester gave; else a minute for a rate.
        assertPeriods(20_000, 20_000, 20_000, rows(0, 1), given, 20_000);
        assertPeriods(60_000, 15_000, 15_000, rows(0, 1), assumed, 15_000);
        // A 0 or an empty cell: the file writes the periods with no event, so its rows are its periods.
        assertPeriods(180_000, 180_000, 180_000, rows(0, 1, 180_000, 0), assumed, 15_000);
        assertPeriods(180_000, 60_000, 60_000, rows(0, 1, 60_000, null, 180_000, 1), measured, 10_000);
        // An empty cell is one of the export's periods for a sum; for a rate it may be another column's.
        assertPeriods(60_000, 10_000, 10_000, rows(0, 1, 10_000, null, 20_000, null, 60_000, 1, 120_000, 1), given, 30_000);
        // As far apart every time: the step the tester gave, beyond a minute, if the distance is a whole number of steps
        // and no row is empty.
        TreeMap<Long, Double> even = rows(0, 1, 180_000, 1, 360_000, 1);
        assertPeriods(10_000, 10_000, 180_000, even, given, 10_000);
        assertPeriods(180_000, 180_000, 180_000, even, given, 25_000);
        assertPeriods(180_000, 180_000, 180_000, even, given, 300_000);
        assertPeriods(180_000, 180_000, 180_000, even, measured, 10_000);
        assertPeriods(180_000, 180_000, 180_000, rows(0, 1, 180_000, 1, 360_000, 0), given, 10_000);
        // A single 0 shows no period where the rows keep no spacing.
        assertPeriods(10_000, 10_000, 120_000, rows(0, 1, 300_000, 1, 420_000, 0), given, 10_000);
    }

    /** The period of a rate's count, of a sum's count and of a sum per second. */
    private static void assertPeriods(long rate, long count, long perSecond, TreeMap<Long, Double> rows, String stepFrom, long step) {
        assertEquals(rate, Conversion.ratePeriod(rows, step, stepFrom), "a rate's, step " + step + " " + stepFrom);
        assertEquals(count, Conversion.period(rows, step, stepFrom, true), "a count's, step " + step + " " + stepFrom);
        assertEquals(perSecond, Conversion.period(rows, step, stepFrom, false), "a sum's per second, step " + step + " " + stepFrom);
    }

    /** F-700: a tenth of the row, a second at most, is no part of a minute; a millisecond more is its share. */
    @Test
    void aRowThatOnlyJustReachesOverTheEdgeIsAllInOrAllOut() {
        // The row from 0 to 10 s holds 9, and the minute begins that long before its end.
        double[][] minutes = {{0, 0}, {1_000, 0}, {1_001, 0.9009}, {8_999, 8.0991}, {9_000, 9}, {10_000, 9}};
        for (double[] m : minutes) {
            long end = 70_000 - (long) m[0];
            TreeMap<Long, Double> total = rows(-200_000, 0, 0, 0, 10_000, 9, end, 9);
            assertEquals(m[1], minute(total, ToolName.Kind.COUNTER, -200_000).get(end), "the minute to " + end);
        }
        // A row of 2 minutes gives half, and one 61 s long is the minute.
        assertEquals(rows(120_000, 6, 181_000, 5), minute(rows(0, 0, 120_000, 12, 181_000, 17), ToolName.Kind.COUNTER, 0));
    }

    @Test
    void aSumPerPeriodCountsAGapsRowAsOneOfTheExportsPeriods() {
        // An empty period is still a period of the export: 0, 60, 120 s with the middle one a gap
        // is a 60 s export, not a 120 s one.
        assertEquals(rows(0, 1, 120_000, 2), convert(rows(0, 60, 60_000, null, 120_000, 120), ToolName.Kind.SUM_PER_PERIOD, 1));
    }

    @Test
    void aSumPerPeriodOfOneRowFallsBackToTheStep() {
        // One row has no spacing; the source's --step (15 s here) stands in. 30 per 15 s is 2 per second.
        assertEquals(rows(1_000, 2), convert(rows(1_000, 30), ToolName.Kind.SUM_PER_PERIOD, 1));
        assertEquals(STEP, Conversion.period(rows(1_000, 30), STEP, null, false));
        assertEquals(STEP, Conversion.period(rows(1_000, 30), STEP, ServerSource.STEP_ASSUMED, true));
    }
}
