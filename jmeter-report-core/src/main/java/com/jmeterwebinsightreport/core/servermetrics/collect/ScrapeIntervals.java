package com.jmeterwebinsightreport.core.servermetrics.collect;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.TreeSet;

/**
 * What a source says it scrapes at (spec 010): the {@code scrapeInterval} of each of Prometheus's active targets, or
 * why it could not be read. The collector takes the largest as the scrape interval, so a rate window of four of them
 * spans at least two scrapes of every target, and says so when the targets disagree.
 */
public final class ScrapeIntervals {

    private final List<Long> distinctMillis;
    private final int targets;
    private final String problem;

    private ScrapeIntervals(List<Long> distinctMillis, int targets, String problem) {
        this.distinctMillis = distinctMillis;
        this.targets = targets;
        this.problem = problem;
    }

    /** Read: one interval per target that reported one, in any order, and how many targets reported one. */
    public static ScrapeIntervals of(List<Long> intervalMillis) {
        if (intervalMillis == null || intervalMillis.isEmpty()) {
            throw new IllegalArgumentException("a read needs at least one interval");
        }
        return new ScrapeIntervals(Collections.unmodifiableList(new ArrayList<>(new TreeSet<>(intervalMillis))),
                intervalMillis.size(), null);
    }

    /** Not read, and why, in a phrase that follows "not read from Prometheus (". */
    public static ScrapeIntervals unknown(String why) {
        return new ScrapeIntervals(Collections.<Long>emptyList(), 0, why == null ? "no reason given" : why);
    }

    public boolean known() { return problem == null; }

    /** Why it was not read; null when it was. */
    public String problem() { return problem; }

    /** How many active targets reported an interval. */
    public int targets() { return targets; }

    /** The intervals the targets reported, each once, smallest first. */
    public List<Long> distinctMillis() { return distinctMillis; }

    /** The largest interval reported: the one a window must cover. */
    public long largestMillis() {
        if (!known()) {
            throw new IllegalStateException("not read: " + problem);
        }
        return distinctMillis.get(distinctMillis.size() - 1);
    }

    /** Whether the targets reported more than one interval. */
    public boolean disagree() {
        return distinctMillis.size() > 1;
    }
}
