package com.jmeterwebinsightreport.core.servermetrics.collect;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The one count of spec 007 (FR-003, FR-004): a series' own spacing, read from three points up, and what its points in
 * the judged time stand on, counted on the data's own grid. The page's {@code readableSpacing} and {@code dataFigures}
 * are held to the same rules by the server parity vectors.
 */
class CoverageTest {

    private static final long MIN = 60_000;

    // ---- the spacing -------------------------------------------------------------------------------------------

    @Test
    void threePointsAtOneGapGiveTheirSpacing() {
        assertEquals(20 * MIN, Coverage.readableSpacingMillis(times(0, 20 * MIN, 40 * MIN)));
    }

    @Test
    void twoPointsSayNothingAboutASpacing() {
        assertEquals(0, Coverage.readableSpacingMillis(times(0, 20 * MIN)));
        assertEquals(0, Coverage.readableSpacingMillis(times(0)));
        assertEquals(0, Coverage.readableSpacingMillis(Collections.<List<Long>>emptyList()));
    }

    @Test
    void aJitteredExportHasNoReadableSpacing() {
        // Every gap different by a millisecond: no gap occurs twice.
        assertEquals(0, Coverage.readableSpacingMillis(times(0, 15_001, 30_003, 45_002, 60_005, 75_004)));
    }

    @Test
    void theCommonGapMustBeAtLeastHalfOfAllGaps() {
        // 60 s twice of five gaps: not half.
        assertEquals(0, Coverage.readableSpacingMillis(times(0, 60_000, 120_000, 130_000, 145_000, 172_000)));
        // 60 s three of five gaps: taken.
        assertEquals(60_000, Coverage.readableSpacingMillis(times(0, 60_000, 120_000, 180_000, 190_000, 215_000)));
    }

    @Test
    void instancesArePooledAndNeverJoined() {
        // Two instances of two points each: two gaps of 60 s, never the 5 s between the instances.
        List<List<Long>> two = new ArrayList<>();
        two.add(Arrays.asList(0L, 60_000L));
        two.add(Arrays.asList(5_000L, 65_000L));
        assertEquals(60_000, Coverage.readableSpacingMillis(two));
    }

    // ---- the figures -------------------------------------------------------------------------------------------

    @Test
    void completeDataReadsOneHundredPercentWhereverItsGridFallsAgainstTheEdges() {
        // Scenario 01: a one-hour run, points at minutes 10, 30 and 50.
        Coverage.Figures f = Coverage.over(one(10 * MIN, 30 * MIN, 50 * MIN), 0, 60 * MIN, 20 * MIN);
        assertEquals(3, f.points());
        assertEquals(3, f.expected());
        assertEquals(1.0, f.coverage());
        assertEquals(10 * MIN, (long) f.firstPoint());
        assertEquals(50 * MIN, (long) f.lastPoint());
        assertEquals(20 * MIN, f.spacingMillis());
        assertNull(f.gapFrom());
        // Scenario 07: ten minutes, a point every minute from second 5.
        Coverage.Figures g = Coverage.over(one(every(5_000, MIN, 10 * MIN)), 0, 10 * MIN + 300, MIN);
        assertEquals(10, g.points());
        assertEquals(1.0, g.coverage());
    }

    @Test
    void aHoleInTheMiddleIsNamedFromTheLastPointBeforeItToTheFirstPointAfterIt() {
        // Scenario 12: every 5 minutes from second 10, the points of minutes 25, 30 and 35 missing.
        List<Long> ts = new ArrayList<>();
        for (long t = 10_000; t < 60 * MIN; t += 5 * MIN) {
            if (t != 10_000 + 25 * MIN && t != 10_000 + 30 * MIN && t != 10_000 + 35 * MIN) {
                ts.add(t);
            }
        }
        Coverage.Figures f = Coverage.over(one(ts), 0, 60 * MIN, 5 * MIN);
        assertEquals(9, f.points());
        assertEquals(12, f.expected());
        assertEquals(0.75, f.coverage());
        assertEquals(10_000 + 20 * MIN, (long) f.gapFrom());
        assertEquals(10_000 + 40 * MIN, (long) f.gapTo());
    }

    @Test
    void aHoleAtTheStartRunsFromTheJudgedTimesEdgeAndOneAtTheEndToIt() {
        // No point in the first 3 minutes of a 10-minute judged time at 1 minute: the hole starts at the edge.
        Coverage.Figures start = Coverage.over(one(3 * MIN, 4 * MIN, 5 * MIN, 6 * MIN, 7 * MIN, 8 * MIN, 9 * MIN,
                10 * MIN), 0, 10 * MIN, MIN);
        assertEquals(8, start.points());
        assertEquals(11, start.expected());
        assertEquals(0L, (long) start.gapFrom());
        assertEquals(3 * MIN, (long) start.gapTo());
        // No point in its last 3 minutes: the hole ends at the edge.
        Coverage.Figures end = Coverage.over(one(0, MIN, 2 * MIN, 3 * MIN, 4 * MIN, 5 * MIN, 6 * MIN, 7 * MIN),
                0, 10 * MIN, MIN);
        assertEquals(7 * MIN, (long) end.gapFrom());
        assertEquals(10 * MIN, (long) end.gapTo());
        // One missed point is not a hole (Grafana waits two intervals before NoData).
        assertNull(Coverage.over(one(0, MIN, 3 * MIN, 4 * MIN), 0, 4 * MIN, MIN).gapFrom());
    }

    @Test
    void aMonthAtOneMillisecondIsCountedByItsPointsNotItsGrid() {
        // Memory by points, not by window/spacing: 30 days at 1 ms is 2.6e9 grid times, past an int (the 5.6 review).
        long month = 30L * 24 * 3600 * 1000;
        Coverage.Figures f = Coverage.over(one(0, 1), 0, month, 1);
        assertEquals(2, f.points());
        assertEquals(month + 1, f.expected());
        assertEquals(1L, (long) f.gapFrom());
        assertEquals(month, (long) f.gapTo());
    }

    @Test
    void theFiguresAreWrittenInTheOwnersWords() {
        // 2026-12-10: "on 9 points · one point every 5 min · coverage 75% (9 of 12)", the hole in UTC.
        List<Long> ts = new ArrayList<>();
        for (long t = 10_000; t < 60 * MIN; t += 5 * MIN) {
            if (t != 10_000 + 25 * MIN && t != 10_000 + 30 * MIN && t != 10_000 + 35 * MIN) {
                ts.add(t);
            }
        }
        Coverage.Figures f = Coverage.over(one(ts), 0, 60 * MIN, 5 * MIN);
        assertEquals("on 9 points · one point every 5 min · coverage 75% (9 of 12)", f.pointsText());
        assertEquals("no point between 1970-01-01T00:20:10Z and 1970-01-01T00:40:10Z (1200 s)", f.gapText());
        assertEquals("on 1 point · one point every 1 min · coverage 9% (1 of 11)",
                Coverage.over(one(0), 0, 10 * MIN, MIN).pointsText());
        assertEquals("on 2 points · spacing not known, so coverage is not counted",
                Coverage.over(one(0, MIN), 0, 10 * MIN, 0).pointsText());
        assertEquals("no point in the judged time", Coverage.over(one(20 * MIN), 0, 10 * MIN, MIN).pointsText());
        assertNull(Coverage.over(one(0, MIN, 2 * MIN), 0, 2 * MIN, MIN).gapText());
    }

    @Test
    void theLongestHoleWinsAndTheEarliestOnATie() {
        Coverage.Figures f = Coverage.over(one(0, 3 * MIN, 6 * MIN, 7 * MIN), 0, 7 * MIN, MIN);
        assertEquals(0L, (long) f.gapFrom());
        assertEquals(3 * MIN, (long) f.gapTo());
    }

    @Test
    void onlyThePointsInsideTheJudgedTimeCountAndAPointJustOutsideAnEdgeIsNotExpected() {
        // The ramp-up of 2 minutes left out: the points before it are not counted, and the grid starts at the first
        // point inside (scenario 14's shape).
        List<Long> ts = new ArrayList<>();
        for (long t = 90_000; t <= 10 * MIN; t += 15_000) {
            ts.add(t);
        }
        Coverage.Figures f = Coverage.over(one(ts), 2 * MIN, 10 * MIN, 15_000);
        assertEquals(33, f.points());
        assertEquals(33, f.expected());
        assertEquals(1.0, f.coverage());
        // A point one millisecond after the end is not counted, and the grid time inside the edge it would have
        // answered is still expected: only a jittered export can do this, when the run ends within its jitter.
        Coverage.Figures g = Coverage.over(one(0, MIN, 2 * MIN + 1), 0, 2 * MIN, MIN);
        assertEquals(2, g.points());
        assertEquals(3, g.expected());
        // A point one millisecond before the start is not counted, and its grid time is outside: nothing expected.
        Coverage.Figures h = Coverage.over(one(-1, MIN - 1, 2 * MIN - 1), 0, 2 * MIN, MIN);
        assertEquals(2, h.points());
        assertEquals(2, h.expected());
        assertEquals(1.0, h.coverage());
    }

    @Test
    void severalInstancesFillEachOthersGridTimesAndOneGridTimeCountsOnce() {
        List<ServerMetricsPayload.InstanceRecord> two = Arrays.asList(
                instance(0, 2 * MIN, 4 * MIN), instance(MIN, 3 * MIN, 4 * MIN));
        Coverage.Figures f = Coverage.over(two, 0, 4 * MIN, MIN);
        assertEquals(5, f.points());
        assertEquals(5, f.expected());
        assertEquals(1.0, f.coverage());
    }

    @Test
    void aGridThatDoesNotStartAtTheRunsFirstSecondIsTheDatasOwn() {
        // Points at seconds 7, 22, 37 ... of a judged time starting at 0: the grid is 7 + 15k.
        Coverage.Figures f = Coverage.over(one(7_000, 22_000, 37_000, 52_000), 0, 60_000, 15_000);
        assertEquals(4, f.points());
        assertEquals(4, f.expected());
    }

    @Test
    void withNoSpacingThePointsAreCountedAndNothingElseIsClaimed() {
        Coverage.Figures one = Coverage.over(one(20 * MIN), 0, 60 * MIN, 0);
        assertEquals(1, one.points());
        assertEquals(-1, one.expected());
        assertTrue(Double.isNaN(one.coverage()));
        assertEquals(0, one.spacingMillis());
        assertNull(one.gapFrom());
        assertEquals(20 * MIN, (long) one.firstPoint());
        Coverage.Figures two = Coverage.over(one(10 * MIN, 50 * MIN), 0, 60 * MIN, 0);
        assertEquals(2, two.points());
    }

    @Test
    void noPointInTheJudgedTimeIsZeroPercent() {
        Coverage.Figures f = Coverage.over(one(61 * MIN), 0, 60 * MIN, MIN);
        assertEquals(0, f.points());
        assertEquals(0.0, f.coverage());
        assertNull(f.firstPoint());
        assertNull(f.gapFrom());
    }

    @Test
    void aPercentIsNeverWrittenAboveWhatTheDataReached() {
        assertEquals("75% (9 of 12)", Coverage.Figures.coverageText(9, 12));
        assertEquals("99% (249 of 250)", Coverage.Figures.coverageText(249, 250));
        assertEquals("66% (2 of 3)", Coverage.Figures.coverageText(2, 3));
        assertEquals("100% (3 of 3)", Coverage.Figures.coverageText(3, 3));
        assertEquals("1 min", Coverage.Figures.durationText(MIN));
        assertEquals("5 min", Coverage.Figures.durationText(5 * MIN));
        assertEquals("15 s", Coverage.Figures.durationText(15_000));
        assertEquals("90 s", Coverage.Figures.durationText(90_000));
        assertEquals("2 h", Coverage.Figures.durationText(120 * MIN));
        assertEquals("250 ms", Coverage.Figures.durationText(250));
    }

    // ---- helpers -----------------------------------------------------------------------------------------------

    private static List<List<Long>> times(long... ts) {
        List<Long> list = new ArrayList<>();
        for (long t : ts) {
            list.add(t);
        }
        return Collections.singletonList(list);
    }

    private static long[] every(long first, long spacing, long before) {
        List<Long> list = new ArrayList<>();
        for (long t = first; t < before; t += spacing) {
            list.add(t);
        }
        long[] out = new long[list.size()];
        for (int i = 0; i < out.length; i++) {
            out[i] = list.get(i);
        }
        return out;
    }

    private static List<ServerMetricsPayload.InstanceRecord> one(long... ts) {
        return Collections.singletonList(instance(ts));
    }

    private static List<ServerMetricsPayload.InstanceRecord> one(List<Long> ts) {
        long[] a = new long[ts.size()];
        for (int i = 0; i < a.length; i++) {
            a[i] = ts.get(i);
        }
        return one(a);
    }

    private static ServerMetricsPayload.InstanceRecord instance(long... ts) {
        ServerMetricsPayload.InstanceRecord inst = new ServerMetricsPayload.InstanceRecord();
        List<ServerMetricsPayload.Point> points = new ArrayList<>();
        for (long t : ts) {
            points.add(new ServerMetricsPayload.Point(t, 1.0));
        }
        inst.setPoints(points);
        return inst;
    }
}
