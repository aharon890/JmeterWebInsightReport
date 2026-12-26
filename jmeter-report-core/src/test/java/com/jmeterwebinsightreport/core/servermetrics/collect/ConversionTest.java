package com.jmeterwebinsightreport.core.servermetrics.collect;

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
        return Conversion.toCatalogueUnit(rows, kind, scale, STEP);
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
        return Conversion.countInTheMinute(rows, kind, 60, STEP, runStart, Long.MAX_VALUE);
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
                        ToolName.Kind.COUNTER, 60, STEP, 0, 30_000));
    }

    @Test
    void aRowThatReachesBackPastTheMinuteGivesItsPartOfIt() {
        // 10 in every 25 s is 24 a minute: the rows at 100, 75 and a part (10 of 25 s) of the one at 50.
        assertEquals(rows(25_000, 24, 50_000, 24, 75_000, 24, 100_000, 24),
                minute(rows(0, 0, 25_000, 10, 50_000, 20, 75_000, 30, 100_000, 40), ToolName.Kind.COUNTER, 0));
        // Rows 5 minutes apart: the average minute of each, as a rate times 60 is.
        assertEquals(rows(300_000, 2.4, 600_000, 0),
                minute(rows(0, 0, 300_000, 12, 600_000, 12), ToolName.Kind.COUNTER, 0));
        assertEquals(rows(0, 120, 300_000, 60), minute(rows(0, 600, 300_000, 300), ToolName.Kind.SUM_PER_PERIOD, 0));
        assertEquals(rows(0, 120, 300_000, 60), minute(rows(0, 2, 300_000, 1), ToolName.Kind.RATE, 0));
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
        assertEquals(rows(0, 2, 60_000, 1, 180_000, 4),
                convert(rows(0, 120, 60_000, 60, 180_000, 240), ToolName.Kind.SUM_PER_PERIOD, 1));
        assertEquals(60_000L, Conversion.period(rows(0, 1, 60_000, 1, 180_000, 1), STEP));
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
        assertEquals(STEP, Conversion.period(rows(1_000, 30), STEP));
    }
}
