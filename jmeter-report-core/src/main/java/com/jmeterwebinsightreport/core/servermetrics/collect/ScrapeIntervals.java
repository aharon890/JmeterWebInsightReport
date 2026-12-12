package com.jmeterwebinsightreport.core.servermetrics.collect;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * What a source says it scrapes at (spec 010): the {@code scrapeInterval} of each of Prometheus's active targets, or
 * why it could not be read. The collector takes the most common as the scrape interval, Prometheus's global
 * {@code scrape_interval} wherever a job does not set its own, and a tie goes to the slower, so four of it still span
 * two scrapes of every target at it. It names the slower targets rather than following them: the largest used to win,
 * and one slow unrelated target set the step and the window of every query (code review 2026-12-12).
 */
public final class ScrapeIntervals {

    private final List<Long> distinctMillis;
    private final Map<Long, Integer> counts;
    private final int targets;
    private final String problem;

    private ScrapeIntervals(List<Long> distinctMillis, Map<Long, Integer> counts, int targets, String problem) {
        this.distinctMillis = distinctMillis;
        this.counts = counts;
        this.targets = targets;
        this.problem = problem;
    }

    /** Read: one interval per target that reported one, in any order, and how many targets reported one. */
    public static ScrapeIntervals of(List<Long> intervalMillis) {
        if (intervalMillis == null || intervalMillis.isEmpty()) {
            throw new IllegalArgumentException("a read needs at least one interval");
        }
        Map<Long, Integer> counts = new TreeMap<>();
        for (Long m : intervalMillis) {
            counts.merge(m, 1, Integer::sum);
        }
        return new ScrapeIntervals(Collections.unmodifiableList(new ArrayList<>(counts.keySet())),
                Collections.unmodifiableMap(counts), intervalMillis.size(), null);
    }

    /** Not read, and why, in a phrase that follows "not read from Prometheus (". */
    public static ScrapeIntervals unknown(String why) {
        return new ScrapeIntervals(Collections.<Long>emptyList(), Collections.<Long, Integer>emptyMap(), 0,
                why == null ? "no reason given" : why);
    }

    public boolean known() { return problem == null; }

    /** Why it was not read; null when it was. */
    public String problem() { return problem; }

    /** How many active targets reported an interval. */
    public int targets() { return targets; }

    /** The intervals the targets reported, each once, smallest first. */
    public List<Long> distinctMillis() { return distinctMillis; }

    /** The interval most targets reported; of several reported by as many, the slowest. */
    public long mostCommonMillis() {
        if (!known()) {
            throw new IllegalStateException("not read: " + problem);
        }
        long best = distinctMillis.get(0);
        for (Long m : distinctMillis) {
            if (counts.get(m) >= counts.get(best)) {
                best = m;
            }
        }
        return best;
    }

    /** Whether another interval was reported by as many targets as the most common one. */
    public boolean tied() {
        if (!known()) {
            return false;
        }
        int top = counts.get(mostCommonMillis());
        int atTop = 0;
        for (int c : counts.values()) {
            if (c == top) atTop++;
        }
        return atTop > 1;
    }

    /** How many targets reported {@code millis}. */
    public int countOf(long millis) {
        Integer c = counts.get(millis);
        return c == null ? 0 : c;
    }

    /** The intervals reported that are slower than {@code millis}, each once, smallest first. */
    public List<Long> slowerThan(long millis) {
        List<Long> out = new ArrayList<>();
        for (Long m : distinctMillis) {
            if (m > millis) out.add(m);
        }
        return out;
    }

    /** Whether the targets reported more than one interval. */
    public boolean disagree() {
        return distinctMillis.size() > 1;
    }
}
