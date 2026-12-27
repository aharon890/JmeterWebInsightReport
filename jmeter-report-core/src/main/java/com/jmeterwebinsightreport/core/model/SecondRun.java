package com.jmeterwebinsightreport.core.model;

/**
 * What shows that a results file holds more than one run, one written behind the other (F-859): a time in which nothing ran,
 * and more threads with samples on both sides of it than JMeter counted there. In one run a thread that ended does not
 * start again.
 */
public final class SecondRun {

    private final long silentFrom;
    private final long silentTo;
    private final int threads;
    private final String thread;
    private final int counted;
    private final boolean countedAfter;

    /**
     * @param silentFrom when the last sample before the silence ended, epoch ms
     * @param silentTo when the first one after it started
     * @param threads how many threads have samples before it and after it
     * @param thread the name of one of them
     * @param counted the running threads JMeter counted in the sample next to the silence
     * @param countedAfter whether that sample is the first one after it, not the last one before it
     */
    public SecondRun(long silentFrom, long silentTo, int threads, String thread, int counted, boolean countedAfter) {
        this.silentFrom = silentFrom;
        this.silentTo = silentTo;
        this.threads = threads;
        this.thread = thread;
        this.counted = counted;
        this.countedAfter = countedAfter;
    }

    public long getSilentFrom() {
        return silentFrom;
    }

    public long getSilentTo() {
        return silentTo;
    }

    public int getThreads() {
        return threads;
    }

    public String getThread() {
        return thread;
    }

    public int getCounted() {
        return counted;
    }

    public boolean isCountedAfter() {
        return countedAfter;
    }

    @Override
    public String toString() {
        return "SecondRun{silent " + silentFrom + "-" + silentTo + ", " + threads + " threads on both sides (" + thread + "), "
                + counted + " counted " + (countedAfter ? "after" : "before") + "}";
    }
}
