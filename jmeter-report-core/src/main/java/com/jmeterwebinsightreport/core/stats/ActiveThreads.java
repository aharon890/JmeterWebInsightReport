package com.jmeterwebinsightreport.core.stats;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * The active threads of a run, second by second and at most, over every engine that ran it (F-290).
 *
 * <p>JMeter's {@code allThreads} is a counter inside one JVM ({@code JMeterContextService}), so in a distributed run a
 * row carries the threads of its own engine alone: the highest one was the busiest engine's, 4 where engines of 3 and
 * 4 threads ran 7. The run's threads at a moment are the counts of all its engines, added up. An engine counts from the
 * start of its first sample to the end of its last one, and between two rows it keeps the count of the earlier one, so
 * an engine that sends nothing for a while still counts and one that ended or died does not.
 *
 * <p><b>Which rows are one engine's.</b> The listener knows ({@link #add}): JMeter tells it the remote host. In a results
 * file the Hostname column tells computers apart ({@link #addFromAFile}), and what runs on one computer, or in a file with
 * no such column, is one engine until its samples prove more ({@link EnginesByName}). With one engine every figure is the
 * highest count of its rows, and with several none is below it.
 */
final class ActiveThreads {

    /** The highest count of the rows, or of what a tool reports of the whole run, by second. */
    private final TreeMap<Long, Integer> highest = new TreeMap<>();
    private final Map<String, Source> sources = new LinkedHashMap<>();
    private final Moments moments;

    ActiveThreads() {
        this(new Moments());
    }

    ActiveThreads(Moments moments) {
        this.moments = moments;
    }

    /** The run's threads. */
    static final class Total {
        /** False when the rows are of several engines that cannot be told apart: there is no count then. */
        final boolean known;
        final int max;
        /** By the second's first millisecond; a second no sample ended in has none. */
        final Map<Long, Integer> bySecond;

        private Total(boolean known, Map<Long, Integer> bySecond) {
            this.known = known;
            this.bySecond = bySecond;
            this.max = bySecond.values().stream().mapToInt(Integer::intValue).max().orElse(0);
        }
    }

    /** One known engine, or one computer of a results file. */
    private static final class Source {
        final Counts counts = new Counts();
        /** The engines on that computer; null for a known engine. */
        EnginesByName names;
    }

    /** The counts of an engine, or of a part of its rows. */
    static final class Counts {
        private long firstStart = Long.MAX_VALUE;
        private long lastEnd = Long.MIN_VALUE;
        private int highest;
        /** By {@link Moments#IN_A_BLOCK} moments: the highest count of each moment plus 1, or 0 for no row. */
        private Map<Long, int[]> blocks = new HashMap<>();

        int highest() {
            return highest;
        }

        /** It counts after this moment, up to and including the end of its last sample. */
        long from() {
            return Math.min(firstStart, lastEnd - 1);
        }

        long to() {
            return lastEnd;
        }

        static Counts of(Collection<Counts> parts) {
            Counts all = new Counts();
            for (Counts part : parts) {
                all.firstStart = Math.min(all.firstStart, part.firstStart);
                all.lastEnd = Math.max(all.lastEnd, part.lastEnd);
                all.highest = Math.max(all.highest, part.highest);
                part.blocks.forEach((at, block) -> copy(block, all.blocks.computeIfAbsent(at, k -> new int[block.length]), 0, 1));
            }
            return all;
        }

        private static void copy(int[] from, int[] to, int first, int momentsInOne) {
            for (int i = 0; i < from.length; i++) {
                int at = first + i / momentsInOne;
                to[at] = Math.max(to[at], from[i]);
            }
        }

        /** The count of its first row, which holds before that row ended as well. */
        private int first() {
            for (int count : blocks.get(blocks.keySet().stream().min(Long::compare).orElseThrow())) {
                if (count > 0) {
                    return count - 1;
                }
            }
            return 0;
        }
    }

    /**
     * The rows that end within one moment count as one, whatever order they arrive in. A moment is a tenth of a second,
     * and twice as long each time the counts would need more than some 20 MB: a long run on many engines, or a script that
     * gives its threads hundreds of names.
     */
    static final class Moments {
        private static final int IN_A_BLOCK = 100;
        private static final int MOST_BLOCKS = 50_000;
        private static final long LONGEST_MS = 24 * 3600 * 1000L;
        private long length = 100;
        private int blocks;
        private final List<Counts> all = new ArrayList<>();

        long length() {
            return length;
        }

        int blocks() {
            return blocks;
        }

        void add(Counts counts, int count, long start, long end) {
            if (counts.lastEnd == Long.MIN_VALUE) {
                all.add(counts);
            }
            counts.firstStart = Math.min(counts.firstStart, start);
            counts.lastEnd = Math.max(counts.lastEnd, end);
            counts.highest = Math.max(counts.highest, count);
            long moment = Math.floorDiv(end, length);
            int[] block = counts.blocks.computeIfAbsent(Math.floorDiv(moment, (long) IN_A_BLOCK), k -> {
                blocks++;
                return new int[IN_A_BLOCK];
            });
            int at = Math.floorMod(moment, IN_A_BLOCK);
            block[at] = Math.max(block[at], Math.min(count, Integer.MAX_VALUE - 1) + 1);
            while (blocks > MOST_BLOCKS && length < LONGEST_MS) {
                twiceAsLong();
            }
        }

        private void twiceAsLong() {
            length *= 2;
            blocks = 0;
            for (Counts counts : all) {
                Map<Long, int[]> longer = new HashMap<>();
                counts.blocks.forEach((at, block) -> Counts.copy(block,
                        longer.computeIfAbsent(Math.floorDiv(at, 2L), k -> new int[IN_A_BLOCK]),
                        Math.floorMod(at, 2) * IN_A_BLOCK / 2, 2));
                counts.blocks = longer;
                blocks += longer.size();
            }
        }

        void forget(Collection<Counts> these) {
            all.removeAll(new HashSet<>(these));
            these.forEach(counts -> blocks -= counts.blocks.size());
        }
    }

    /**
     * A sample's count, of an engine the producer knows.
     *
     * @param threads the threads active in the engine when the sample ended
     * @param engine the remote engine's name, or "" for the computer that started the run
     */
    synchronized void add(int threads, long start, long end, String engine) {
        count("engine " + engine, threads, start, end);
    }

    /**
     * A sample's count, of a results file.
     *
     * @param hostname the row's Hostname, or null
     * @param threadName the thread's name as JMeter gives it, or a script, or null
     * @param label the row's label
     * @param unbroken the sample ran from {@code start} to {@code end}: it is no transaction and held no pause
     */
    synchronized void addFromAFile(int threads, long start, long end, String hostname, String threadName, String label,
                                   boolean unbroken) {
        String computer = "computer " + (hostname == null ? "" : hostname);
        boolean first = !sources.containsKey(computer);
        Source source = count(computer, threads, start, end);
        if (first) {
            source.names = new EnginesByName(moments);
        }
        source.names.add(Math.max(0, threads), start, end, threadName, label, unbroken);
    }

    private Source count(String name, int threads, long start, long end) {
        int count = Math.max(0, threads);
        report(count, end);
        Source source = sources.computeIfAbsent(name, k -> new Source());
        moments.add(source.counts, count, start, end);
        return source;
    }

    /** The whole run's count at {@code time}, from a tool that reports it itself. */
    synchronized void report(int threads, long time) {
        highest.merge(secondOf(time), Math.max(0, threads), Math::max);
    }

    synchronized void clear() {
        highest.clear();
        sources.clear();
        moments.forget(new ArrayList<>(moments.all));
        moments.length = 100;
    }

    static long secondOf(long time) {
        return time / 1000 * 1000;
    }

    synchronized Total total() {
        List<Counts> engines = new ArrayList<>();
        for (Source source : sources.values()) {
            List<Counts> these = source.names == null ? List.of(source.counts) : source.names.engines(source.counts);
            if (these == null) {
                return new Total(false, Map.of());
            }
            engines.addAll(these);
        }
        return new Total(true, engines.size() < 2 ? new HashMap<>(highest) : addUp(engines));
    }

    private Map<Long, Integer> addUp(List<Counts> engines) {
        Map<Long, Integer> bySecond = new HashMap<>(highest);
        TreeSet<Long> blocks = new TreeSet<>();
        engines.forEach(e -> blocks.addAll(e.blocks.keySet()));
        int[] now = engines.stream().mapToInt(Counts::first).toArray();
        for (long block : blocks) {
            int[][] counts = engines.stream().map(e -> e.blocks.get(block)).toArray(int[][]::new);
            for (int i = 0; i < Moments.IN_A_BLOCK; i++) {
                boolean any = false;
                for (int e = 0; e < now.length; e++) {
                    if (counts[e] != null && counts[e][i] > 0) {
                        now[e] = counts[e][i] - 1;
                        any = true;
                    }
                }
                if (any) {
                    long from = (block * Moments.IN_A_BLOCK + i) * moments.length;
                    long to = from + moments.length - 1;
                    int most = mostAtOnce(engines, now, from, to);
                    highest.subMap(secondOf(from), true, secondOf(to), true).keySet()
                            .forEach(second -> bySecond.merge(second, most, Math::max));
                }
            }
        }
        return bySecond;
    }

    /**
     * The most threads at one time from {@code first} to {@code last}: just as an engine's last sample ends, or at
     * {@code last}. An engine that starts where another one ended is not added to it.
     */
    private static int mostAtOnce(List<Counts> engines, int[] now, long first, long last) {
        long most = threadsAt(engines, now, last);
        for (Counts e : engines) {
            if (e.to() >= first && e.to() < last) {
                most = Math.max(most, threadsAt(engines, now, e.to()));
            }
        }
        return (int) Math.min(most, Integer.MAX_VALUE);
    }

    private static long threadsAt(List<Counts> engines, int[] now, long time) {
        long threads = 0;
        for (int e = 0; e < now.length; e++) {
            if (engines.get(e).from() < time && time <= engines.get(e).to()) {
                threads += now[e];
            }
        }
        return threads;
    }
}
