package com.jmeterwebinsightreport.core.stats;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;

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
 *
 * <p><b>Which engines ran together.</b> A results file can hold several runs, and a computer can have another name in each
 * of them. Two computers are added up only when their samples show them running at the same time ({@link Times}): they
 * came close, or took turns again and again. A row of one ends the count of every computer that never ran together with
 * it. A minute without any sample ends the count of them all, until their next rows.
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
        /** True when the rows name several computers and do not show that all of them ran together. */
        final boolean computersApart;
        /** By the second's first millisecond; a second no sample ended in has none. */
        final Map<Long, Integer> bySecond;

        private Total(boolean known, boolean computersApart, Map<Long, Integer> bySecond) {
            this.known = known;
            this.computersApart = computersApart;
            this.bySecond = bySecond;
            this.max = bySecond.values().stream().mapToInt(Integer::intValue).max().orElse(0);
        }
    }

    /** One known engine, or one computer of a results file. */
    private static final class Source {
        final Counts counts = new Counts();
        /** The engines on that computer; null for a known engine. */
        EnginesByName names;
        /** When its samples ran, with the stamp as their start and as their end; null for a known engine: it is of one run. */
        Times byStart;
        Times byEnd;

        /** Whether the stamps are starts or ends: read the wrong way, a long sample would run into the next JMeter's time. */
        boolean ranTogetherWith(Source other) {
            return this == other || byStart == null || other.byStart == null
                    || byStart.ranTogetherWith(other.byStart) && byEnd.ranTogetherWith(other.byEnd);
        }
    }

    /**
     * When the samples of a computer ran, in half seconds. JMeter reads its computer's name once, as it starts, so a
     * computer under a new name is a new JMeter, and that needs more than a second to begin. Samples a second or more
     * apart never meet here, and those less than half a second apart always do.
     */
    private static final class Times {
        private static final long SLOT_MS = 500;
        private static final int IN_A_BLOCK = 4096;
        private static final long MOST_SLOTS = 24 * 3600 * 1000L / SLOT_MS;
        /** A file's next run seldom begins sooner. In a test that pauses for longer, an engine counts again from its next row on. */
        private static final long SILENCE_MS = 60_000;
        /** Computers with rare requests may never meet, but they take turns. Runs one after the other take one turn for each new run. */
        private static final int TURNS_OF_ENGINES = 10;
        private final TreeMap<Long, BitSet> blocks = new TreeMap<>();

        void add(long start, long end) {
            long last = Math.floorDiv(end + SLOT_MS / 2, SLOT_MS);
            long first = Math.max(Math.floorDiv(start - SLOT_MS / 2, SLOT_MS), last - MOST_SLOTS);
            for (long block = Math.floorDiv(first, (long) IN_A_BLOCK); block * IN_A_BLOCK <= last; block++) {
                long slot = block * IN_A_BLOCK;
                blocks.computeIfAbsent(block, k -> new BitSet(IN_A_BLOCK))
                        .set((int) Math.max(0, first - slot), (int) Math.min(IN_A_BLOCK, last - slot + 1));
            }
        }

        boolean ranTogetherWith(Times other) {
            return meet(other) || takeTurnsWith(other);
        }

        /** Whether a sample of one followed a sample of the other, within a minute, often enough. They never meet. */
        private boolean takeTurnsWith(Times other) {
            Times one = this;
            Times two = other;
            long at = first();
            if (other.first() < at) {
                one = other;
                two = this;
                at = other.first();
            }
            for (int turns = 0; turns < TURNS_OF_ENGINES; ) {
                at = two.next(at);
                if (at == Long.MAX_VALUE) {
                    return false;
                }
                if ((at - one.last(at)) * SLOT_MS <= SILENCE_MS) {
                    turns++;
                }
                Times three = one;
                one = two;
                two = three;
            }
            return true;
        }

        private long first() {
            return next(blocks.firstKey() * IN_A_BLOCK);
        }

        /** The first half second from this one on that holds a sample, or Long.MAX_VALUE. */
        private long next(long slot) {
            for (Map.Entry<Long, BitSet> block : blocks.tailMap(Math.floorDiv(slot, (long) IN_A_BLOCK), true).entrySet()) {
                int bit = block.getValue().nextSetBit((int) Math.max(0, slot - block.getKey() * IN_A_BLOCK));
                if (bit >= 0) {
                    return block.getKey() * IN_A_BLOCK + bit;
                }
            }
            return Long.MAX_VALUE;
        }

        /** The last half second up to this one that holds a sample; there is one. */
        private long last(long slot) {
            Map.Entry<Long, BitSet> block = blocks.floorEntry(Math.floorDiv(slot, (long) IN_A_BLOCK));
            int bit = block.getValue().previousSetBit((int) Math.min(IN_A_BLOCK - 1, slot - block.getKey() * IN_A_BLOCK));
            return bit >= 0 ? block.getKey() * IN_A_BLOCK + bit : last(block.getKey() * IN_A_BLOCK - 1);
        }

        private boolean meet(Times other) {
            return blocks.entrySet().stream().anyMatch(block -> {
                BitSet theOthers = other.blocks.get(block.getKey());
                return theOthers != null && theOthers.intersects(block.getValue());
            });
        }

        /** The ends of the long times in which none of these had a sample running. */
        static Deque<Long> endsOfSilences(Collection<Times> all) {
            Times any = new Times();
            all.forEach(times -> times.blocks.forEach((at, block) -> any.blocks.computeIfAbsent(at, k -> new BitSet(IN_A_BLOCK)).or(block)));
            Deque<Long> ends = new ArrayDeque<>();
            long lastSlot = Long.MAX_VALUE;
            for (Map.Entry<Long, BitSet> block : any.blocks.entrySet()) {
                for (int from = block.getValue().nextSetBit(0); from >= 0; ) {
                    long slot = block.getKey() * IN_A_BLOCK + from;
                    if (lastSlot != Long.MAX_VALUE && (slot - lastSlot) * SLOT_MS > SILENCE_MS) {
                        ends.add(slot * SLOT_MS);
                    }
                    int to = block.getValue().nextClearBit(from);
                    lastSlot = block.getKey() * IN_A_BLOCK + to;
                    from = block.getValue().nextSetBit(to);
                }
            }
            return ends;
        }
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
        private static final long SHORTEST_MS = 100;
        private long length;
        private int blocks;
        private final List<Counts> all = new ArrayList<>();

        Moments() {
            this(SHORTEST_MS);
        }

        Moments(long length) {
            this.length = length;
        }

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
     * @param ofItsGroup the count is of the thread's group alone (JMeter's grpThreads), as in a file without allThreads
     */
    synchronized void addFromAFile(int threads, long start, long end, String hostname, String threadName, String label,
                                   boolean unbroken, boolean ofItsGroup) {
        String computer = "computer " + (hostname == null ? "" : hostname);
        boolean first = !sources.containsKey(computer);
        Source source = count(computer, threads, start, end);
        if (first) {
            source.names = new EnginesByName(moments);
            source.byStart = new Times();
            source.byEnd = new Times();
        }
        source.byStart.add(start, end);
        source.byEnd.add(start - (end - start), start);
        source.names.add(Math.max(0, threads), start, end, threadName, label, unbroken, ofItsGroup);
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
        moments.length = Moments.SHORTEST_MS;
    }

    static long secondOf(long time) {
        return time / 1000 * 1000;
    }

    synchronized Total total() {
        List<Counts> engines = new ArrayList<>();
        List<Source> computers = new ArrayList<>();
        for (Source source : sources.values()) {
            List<Counts> these = source.names == null ? List.of(source.counts) : source.names.engines(source.counts);
            if (these == null) {
                return new Total(false, false, Map.of());
            }
            for (Counts engine : these) {
                engines.add(engine);
                computers.add(source);
            }
        }
        if (engines.size() < 2) {
            return new Total(true, false, new HashMap<>(highest));
        }
        BitSet[] together = together(computers);
        return new Total(true, Stream.of(together).anyMatch(these -> these.cardinality() < engines.size()),
                addUp(engines, computers, together));
    }

    /** By engine: those that ran together with it, itself among them. */
    private static BitSet[] together(List<Source> computers) {
        Map<Source, BitSet> byComputer = new HashMap<>();
        for (Source computer : computers) {
            byComputer.computeIfAbsent(computer, k -> {
                BitSet these = new BitSet();
                for (int e = 0; e < computers.size(); e++) {
                    these.set(e, computer.ranTogetherWith(computers.get(e)));
                }
                return these;
            });
        }
        return computers.stream().map(byComputer::get).toArray(BitSet[]::new);
    }

    /** @param computers of each engine, the computer it ran on */
    private Map<Long, Integer> addUp(List<Counts> engines, List<Source> computers, BitSet[] together) {
        Deque<Long> silences = Times.endsOfSilences(computers.stream().distinct()
                .flatMap(c -> Stream.of(c.byStart, c.byEnd)).filter(Objects::nonNull).collect(Collectors.toList()));
        Map<Long, Integer> bySecond = new HashMap<>(highest);
        TreeSet<Long> blocks = new TreeSet<>();
        engines.forEach(e -> blocks.addAll(e.blocks.keySet()));
        int[] now = engines.stream().mapToInt(Counts::first).toArray();
        BitSet running = new BitSet();
        running.set(0, now.length);
        for (long block : blocks) {
            int[][] counts = engines.stream().map(e -> e.blocks.get(block)).toArray(int[][]::new);
            for (int i = 0; i < Moments.IN_A_BLOCK; i++) {
                BitSet rows = new BitSet();
                for (int e = 0; e < now.length; e++) {
                    if (counts[e] != null && counts[e][i] > 0) {
                        now[e] = counts[e][i] - 1;
                        rows.set(e);
                    }
                }
                if (rows.isEmpty()) {
                    continue;
                }
                long from = (block * Moments.IN_A_BLOCK + i) * moments.length;
                long to = from + moments.length - 1;
                while (!silences.isEmpty() && silences.peek() <= to) {
                    silences.poll();
                    running.clear();
                }
                rows.stream().forEach(e -> running.and(together[e]));
                running.or(rows);
                int most = mostTogether(engines, now, rows, running, together, from, to);
                highest.subMap(secondOf(from), true, secondOf(to), true).keySet()
                        .forEach(second -> bySecond.merge(second, most, Math::max));
            }
        }
        return bySecond;
    }

    /** The most threads of engines that all ran together, one that has a row in this moment among them. */
    private static int mostTogether(List<Counts> engines, int[] now, BitSet rows, BitSet running, BitSet[] together, long from, long to) {
        int most = 0;
        for (int row = rows.nextSetBit(0); row >= 0; row = rows.nextSetBit(row + 1)) {
            BitSet these = (BitSet) running.clone();
            these.and(together[row]);
            for (int e = these.nextSetBit(0); e >= 0; e = these.nextSetBit(e + 1)) {
                these.and(together[e]);
            }
            // One engine's count is among the highest already
            if (these.cardinality() > 1) {
                most = Math.max(most, mostAtOnce(engines, now, these, from, to));
            }
            if (these.equals(running)) {
                break;
            }
        }
        return most;
    }

    /**
     * The most threads at one time from {@code first} to {@code last}: just as an engine's last sample ends, or at
     * {@code last}. An engine that starts where another one ended is not added to it.
     */
    private static int mostAtOnce(List<Counts> engines, int[] now, BitSet these, long first, long last) {
        long most = threadsAt(engines, now, these, last);
        for (int e = these.nextSetBit(0); e >= 0; e = these.nextSetBit(e + 1)) {
            long end = engines.get(e).to();
            if (end >= first && end < last) {
                most = Math.max(most, threadsAt(engines, now, these, end));
            }
        }
        return (int) Math.min(most, Integer.MAX_VALUE);
    }

    private static long threadsAt(List<Counts> engines, int[] now, BitSet these, long time) {
        long threads = 0;
        for (int e = these.nextSetBit(0); e >= 0; e = these.nextSetBit(e + 1)) {
            if (engines.get(e).from() < time && time <= engines.get(e).to()) {
                threads += now[e];
            }
        }
        return threads;
    }
}
