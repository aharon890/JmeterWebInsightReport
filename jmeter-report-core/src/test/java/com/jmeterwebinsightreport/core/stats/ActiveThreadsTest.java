package com.jmeterwebinsightreport.core.stats;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What the threads of a long run cost, and that they still count right then. The figures: {@link DistributedThreadsTest}. */
class ActiveThreadsTest {

    private static final long T0 = 1_700_000_000_000L;
    private static final int HOUR = 3600_000;

    @Test
    void aLongRunOnManyEnginesCountsInLongerMoments() {
        ActiveThreads.Moments moments = new ActiveThreads.Moments();
        ActiveThreads threads = new ActiveThreads(moments);
        Map<Long, Integer> expected = new TreeMap<>();
        // 40 engines, 5 hours, a sample every 7 s on each; from 10,004 s on with 3 threads instead of 1
        for (long at = 0; at < 5 * HOUR; at += 7000) {
            int count = at < 10_004_000 ? 1 : 3;
            for (int engine = 0; engine < 40; engine++) {
                threads.add(count, T0 + at, T0 + at + 500, "load-" + engine);
            }
            expected.put(T0 + at, 40 * count);
        }
        assertTrue(moments.blocks() <= 50_000, moments.blocks() + " blocks of counts");
        assertTrue(moments.length() > 100, "moments of " + moments.length() + " ms: too short a run for this test");
        assertEquals(expected, new TreeMap<>(threads.total().bySecond));
    }

    @Test
    void aNameForEverySampleIsNotKept() {
        ActiveThreads.Moments moments = new ActiveThreads.Moments();
        ActiveThreads threads = new ActiveThreads(moments);
        for (int sample = 0; sample < 200_000; sample++) {
            threads.addFromAFile(5, T0 + sample * 100L, T0 + sample * 100L + 90, null, "user" + sample + "-Users 1-" + (sample % 5 + 1), "GET /a", true, false);
        }
        assertTrue(moments.blocks() <= 2100, moments.blocks() + " blocks of counts, for the 2,000 of the run itself");
        assertEquals(5, threads.total().max);
    }

    @Test
    void requestsThatAllRunAtOnceEndTheSearchForAPartToKeep() {
        // 49,000 requests of 6 s side by side, looked for in four windows of 5 s: every part of a second has all of them
        ActiveThreads threads = new ActiveThreads();
        assertTimeoutPreemptively(Duration.ofSeconds(20), () -> {
            for (int thread = 1; thread <= 49_000; thread++) {
                threads.addFromAFile(49_000, T0 + thread % 100, T0 + thread % 100 + 6000, null, "Users 1-" + thread, "GET /a", true, false);
            }
            assertEquals(49_000, threads.total().max);
        });
    }

    @Test
    void aBusyRunKeepsAPartOfItsSamples() {
        EnginesByName names = new EnginesByName(new ActiveThreads.Moments());
        for (int sample = 0; sample < 1_000_000; sample++) {
            names.add(500, T0 + sample / 100, T0 + sample / 100 + 5, "Users 1-" + (sample % 500 + 1), "GET /a", true, false);
            assertTrue(names.samples() <= 100_000, "samples kept");
        }
        assertTrue(names.samples() > 10_000, names.samples() + " samples kept");
    }

    @Test
    void aSampleOfThreeHundredYearsTakesNoMoreRoomThanADay() {
        ActiveThreads threads = new ActiveThreads();
        for (int row = 0; row < 3; row++) {
            threads.addFromAFile(5, T0 + row, T0 + row + 300L * 365 * 24 * HOUR, "computer-" + row % 2, "Users 1-1", "GET /a", true, false);
        }
        assertEquals(10, threads.total().max);
    }

    @Test
    void inALongMomentOnlyComputersThatRanTogetherAreAddedUp() {
        // One computer of 5 threads, 10 s later two of 3 and 4 together, and all of it within one moment of a minute
        ActiveThreads threads = new ActiveThreads(new ActiveThreads.Moments(60_000));
        threads.addFromAFile(5, 0, 1000, "alone", null, "GET /a", true, false);
        threads.addFromAFile(3, 11_000, 12_000, "three", null, "GET /a", true, false);
        threads.addFromAFile(4, 11_000, 12_000, "four", null, "GET /a", true, false);
        assertEquals(7, threads.total().max);

        // One of 4 all the time, and beside it one of 3, one of 5, and the one of 3 again
        ActiveThreads inTurn = new ActiveThreads(new ActiveThreads.Moments(60_000));
        for (int second = 0; second < 30; second++) {
            inTurn.addFromAFile(4, second * 1000, second * 1000 + 1000, "always", null, "GET /a", true, false);
        }
        inTurn.addFromAFile(3, 0, 1000, "first", null, "GET /a", true, false);
        inTurn.addFromAFile(5, 11_000, 12_000, "second", null, "GET /a", true, false);
        inTurn.addFromAFile(3, 20_000, 21_000, "first", null, "GET /a", true, false);
        assertEquals(9, inTurn.total().max);

        ActiveThreads apart = new ActiveThreads(new ActiveThreads.Moments(60_000));
        apart.addFromAFile(5, 0, 1000, "first", null, "GET /a", true, false);
        apart.addFromAFile(3, 11_000, 12_000, "second", null, "GET /a", true, false);
        assertEquals(Map.of(1000L, 5, 12_000L, 3), apart.total().bySecond, "as the rows have it");
    }
}
