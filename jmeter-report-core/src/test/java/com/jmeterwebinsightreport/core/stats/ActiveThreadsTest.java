package com.jmeterwebinsightreport.core.stats;

import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
            threads.addFromAFile(5, T0 + sample * 100L, T0 + sample * 100L + 90, null, "user" + sample + "-Users 1-" + (sample % 5 + 1), "GET /a", true);
        }
        assertTrue(moments.blocks() <= 2100, moments.blocks() + " blocks of counts, for the 2,000 of the run itself");
        assertEquals(5, threads.total().max);
    }
}
