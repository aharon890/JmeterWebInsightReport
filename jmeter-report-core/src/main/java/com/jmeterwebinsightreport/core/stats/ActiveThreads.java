package com.jmeterwebinsightreport.core.stats;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The active threads of a run, second by second and at most, over every engine that ran it (F-290).
 *
 * <p>JMeter's {@code allThreads} is a counter inside one JVM ({@code JMeterContextService}), so in a distributed run a
 * row carries the threads of its own engine alone: the highest one was the busiest engine's, 4 where engines of 3 and
 * 4 threads ran 7. The run's threads at a moment are the counts of all its engines, added up. An engine counts from the
 * start of its first sample to the end of its last one, and between two rows it keeps the count of the earlier one, so
 * an engine that sends nothing for a while still counts and one that ended or died does not. With one engine every
 * figure is the highest count of its rows.
 *
 * <p><b>Which rows are one engine's.</b> The producer names the engine where it knows it ({@code RunSample.engine}: the
 * listener's remote host, a results file's Hostname column). Two engines on one computer have one Hostname, and most
 * files have no such column, so the names of the threads decide as well: JMeter puts the host it was given with
 * {@code -R} in front of a remote thread's name ({@code 10.0.0.1:1099-Users 1-3}, {@code load-1-Users 1-3}). That a name
 * begins with a host cannot be read off one name, as a group may be called anything. It is read off two: a JVM numbers
 * its groups, so <em>one number under two names at one time is two JVMs</em>, and what stands before the part the
 * two names share is their hosts. JMeter gives a run on one engine no such pair, so its rows are never split. Where there
 * is one and the names give no hosts, the engines cannot be told apart and the run has no number ({@link Total#known}).
 */
final class ActiveThreads {

    /** The rows that end within this many milliseconds count as one moment, whatever order they arrive in. */
    private static final int MOMENT_MS = 100;
    private static final int MOMENTS_IN_A_BLOCK = 100;
    /** With more names than this for the groups of one engine, a script names the threads, and no name is JMeter's. */
    private static final int MOST_GROUPS = 1000;

    /** By the engine the producer named ("" for none), then by group. */
    private final Map<String, Map<String, Group>> engines = new ConcurrentHashMap<>();
    /** What a tool other than JMeter reports of the whole run itself, by second. */
    private final Map<Long, Integer> reported = new ConcurrentHashMap<>();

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

    /** One thread group of one engine, by the name in front of its threads' numbers ({@code host-Users 1}). */
    private static final class Group {
        final String name;
        final String number;
        private long firstStart = Long.MAX_VALUE;
        private long lastStart = Long.MIN_VALUE;
        private long lastEnd = Long.MIN_VALUE;
        /** Its threads seen, of the first 64: thread n is bit n - 1. */
        private long threads;
        /** By {@link #MOMENTS_IN_A_BLOCK} moments: the highest count of each moment plus 1, or 0 for no row. */
        private final Map<Long, int[]> counts = new HashMap<>();

        Group(String name, String number) {
            this.name = name;
            this.number = number;
        }

        synchronized void add(int count, long start, long end, int thread) {
            firstStart = Math.min(firstStart, start);
            lastStart = Math.max(lastStart, start);
            lastEnd = Math.max(lastEnd, end);
            if (thread >= 1 && thread <= Long.SIZE) {
                threads |= 1L << (thread - 1);
            }
            long moment = Math.floorDiv(end, (long) MOMENT_MS);
            int[] block = counts.computeIfAbsent(Math.floorDiv(moment, (long) MOMENTS_IN_A_BLOCK),
                    k -> new int[MOMENTS_IN_A_BLOCK]);
            int at = Math.floorMod(moment, MOMENTS_IN_A_BLOCK);
            block[at] = Math.max(block[at], Math.min(Math.max(0, count), Integer.MAX_VALUE - 1) + 1);
        }

        /** It ran after this moment, up to and including the end of its last sample. */
        synchronized long from() {
            return Math.min(firstStart, lastEnd - 1);
        }

        /**
         * True when this group and {@code other} cannot be of one JVM: they have one number, a thread number in common,
         * and ran at the same time. (A script that names threads after its users gives a group many names, but each
         * thread keeps its number.) Names with no host in them say only that something is wrong, so there the samples
         * must begin in turns, and by more than a moment: a last sample placed too late, in a file stamped with the end
         * of its samples, is no overlap with the group that followed.
         */
        boolean isOfAnotherJvmThan(Group other) {
            if (!number.equals(other.number) || (threads & other.threads) == 0) {
                return false;
            }
            return shared(name, other.name).isEmpty()
                    ? Math.min(lastStart, other.lastStart) - Math.max(firstStart, other.firstStart) > MOMENT_MS
                    : Math.min(lastEnd, other.lastEnd) > Math.max(from(), other.from());
        }
    }

    /** One engine: the rows of all its groups. */
    private static final class Engine {
        /** It counts after {@code from}, up to and including {@code to}. */
        long from = Long.MAX_VALUE;
        long to = Long.MIN_VALUE;
        final TreeMap<Long, int[]> counts = new TreeMap<>();
        /** The count of its latest row; before its first one ended, that one's. */
        int now;

        Engine add(Group g) {
            synchronized (g) {
                to = Math.max(to, g.lastEnd);
                from = Math.min(from, g.from());
                g.counts.forEach((block, of) -> {
                    int[] mine = counts.computeIfAbsent(block, k -> new int[MOMENTS_IN_A_BLOCK]);
                    for (int i = 0; i < of.length; i++) {
                        mine[i] = Math.max(mine[i], of[i]);
                    }
                });
            }
            return this;
        }

        void begin() {
            for (int count : counts.firstEntry().getValue()) {
                if (count > 0) {
                    now = count - 1;
                    return;
                }
            }
        }
    }

    /**
     * A sample's count.
     *
     * @param threads the threads active in the engine when the sample ended
     * @param threadName the thread's name as JMeter gives it, or null
     * @param engine the engine that ran it, as far as the producer knows, or null
     */
    void add(int threads, long start, long end, String threadName, String engine) {
        Map<String, Group> groups = engines.computeIfAbsent(engine == null ? "" : engine, k -> new ConcurrentHashMap<>());
        int dash = threadName == null ? -1 : threadName.lastIndexOf('-');
        int space = dash < 0 ? -1 : threadName.lastIndexOf(' ', dash);
        // JMeter's form, "<group> <its number>-<the thread's number>"; any other name says nothing of its engine
        boolean named = space >= 0 && isNumber(threadName, space + 1, dash)
                && isNumber(threadName, dash + 1, threadName.length());
        String key = named ? threadName.substring(0, dash) : "";
        Group group = groups.get(key);
        if (group == null) {
            Group made = !named || groups.size() >= MOST_GROUPS ? new Group("", "")
                    : new Group(key.substring(0, space), key.substring(space + 1));
            group = groups.computeIfAbsent(made.number.isEmpty() ? "" : key, k -> made);
        }
        group.add(threads, start, end, named && threadName.length() - dash <= 3
                ? Integer.parseInt(threadName.substring(dash + 1)) : 0);
    }

    /** The whole run's count at {@code time}, from a tool that reports it itself. */
    void report(int threads, long time) {
        reported.merge(secondOf(time), Math.max(0, threads), Math::max);
    }

    void clear() {
        engines.clear();
        reported.clear();
    }

    static long secondOf(long time) {
        return time / 1000 * 1000;
    }

    private static boolean isNumber(String s, int from, int to) {
        for (int i = from; i < to; i++) {
            if (s.charAt(i) < '0' || s.charAt(i) > '9') {
                return false;
            }
        }
        return from < to;
    }

    Total total() {
        List<Engine> all = toldApart();
        Map<Long, Integer> bySecond = all == null ? new HashMap<>() : addUp(all);
        reported.forEach((second, threads) -> bySecond.merge(second, threads, Math::max));
        return new Total(all != null, bySecond);
    }

    private static Map<Long, Integer> addUp(List<Engine> engines) {
        Map<Long, Integer> bySecond = new HashMap<>();
        TreeSet<Long> blocks = new TreeSet<>();
        for (Engine e : engines) {
            blocks.addAll(e.counts.keySet());
            e.begin();
        }
        for (long block : blocks) {
            for (int i = 0; i < MOMENTS_IN_A_BLOCK; i++) {
                boolean any = false;
                for (Engine e : engines) {
                    int[] counts = e.counts.get(block);
                    if (counts != null && counts[i] > 0) {
                        e.now = counts[i] - 1;
                        any = true;
                    }
                }
                if (any) {
                    long from = (block * MOMENTS_IN_A_BLOCK + i) * MOMENT_MS;
                    bySecond.merge(secondOf(from), mostAtOnce(engines, from, from + MOMENT_MS - 1), Math::max);
                }
            }
        }
        return bySecond;
    }

    /**
     * The most threads at one time from {@code first} to {@code last}: just as an engine's last sample ends, or at
     * {@code last}. An engine that starts where another one ended is not added to it.
     */
    private static int mostAtOnce(List<Engine> engines, long first, long last) {
        long most = threadsAt(engines, last);
        for (Engine e : engines) {
            if (e.to >= first && e.to < last) {
                most = Math.max(most, threadsAt(engines, e.to));
            }
        }
        return (int) Math.min(most, Integer.MAX_VALUE);
    }

    private static long threadsAt(List<Engine> engines, long time) {
        long threads = 0;
        for (Engine e : engines) {
            if (e.from < time && time <= e.to) {
                threads += e.now;
            }
        }
        return threads;
    }

    // ---- which rows are one engine's ----

    /** The engines, or null when the rows are of several and cannot be told apart. */
    private List<Engine> toldApart() {
        List<Engine> found = new ArrayList<>();
        for (Map<String, Group> groups : engines.values()) {
            Collection<Engine> these = toldApart(new ArrayList<>(groups.values()));
            if (these == null) {
                return null;
            }
            found.addAll(these);
        }
        return found;
    }

    private static Collection<Engine> toldApart(List<Group> groups) {
        List<Group[]> ofTwoJvms = new ArrayList<>();
        if (groups.size() < MOST_GROUPS) {
            for (int i = 0; i < groups.size(); i++) {
                for (int j = i + 1; j < groups.size(); j++) {
                    if (groups.get(i).isOfAnotherJvmThan(groups.get(j))) {
                        ofTwoJvms.add(new Group[]{groups.get(i), groups.get(j)});
                    }
                }
            }
        }
        if (ofTwoJvms.isEmpty()) {
            Engine one = new Engine();
            groups.forEach(one::add);
            return List.of(one);
        }
        Map<Group, String> hosts = hosts(groups, ofTwoJvms);
        if (hosts == null) {
            return null;
        }
        Map<String, Engine> byHost = new LinkedHashMap<>();
        // A thread some script named is of an engine whose other threads are here: its rows add nothing
        hosts.forEach((group, host) -> byHost.computeIfAbsent(host, k -> new Engine()).add(group));
        return byHost.values();
    }

    /**
     * The host in front of each group's name, or null when the names give none. A host and a group may both have dashes
     * in their names ({@code eu-1-web-shop}), so there can be several ways to cut the names. The one with the fewest
     * engines is taken that keeps apart what one JVM cannot hold.
     */
    private static Map<Group, String> hosts(List<Group> groups, List<Group[]> ofTwoJvms) {
        Set<String> beforeMostInCommon = new TreeSet<>();
        for (Group g : groups) {
            String most = "";
            for (Group other : groups) {
                if (other != g && other.number.equals(g.number)) {
                    String shared = shared(g.name, other.name);
                    most = shared.length() > most.length() ? shared : most;
                }
            }
            if (!most.isEmpty()) {
                beforeMostInCommon.add(g.name.substring(0, g.name.length() - most.length()));
            }
        }
        Map<Group, String> beforeLeast = new HashMap<>();
        for (Group[] two : ofTwoJvms) {
            String shared = shared(two[0].name, two[1].name);
            for (Group g : two) {
                if (!shared.isEmpty()) {
                    beforeLeast.merge(g, g.name.substring(0, g.name.length() - shared.length()),
                            (a, b) -> a.length() >= b.length() ? a : b);
                }
            }
        }
        Map<Group, String> hosts = cut(groups, ofTwoJvms, beforeMostInCommon, false);
        if (hosts == null) {
            hosts = cut(groups, ofTwoJvms, beforeMostInCommon, true);
        }
        if (hosts == null) {
            hosts = cut(groups, ofTwoJvms, new TreeSet<>(beforeLeast.values()), true);
        }
        return hosts;
    }

    /** Each group with the shortest or longest of {@code hosts} its name begins with, or null when that cannot be. */
    private static Map<Group, String> cut(List<Group> groups, List<Group[]> ofTwoJvms, Set<String> hosts, boolean longest) {
        Map<Group, String> found = new LinkedHashMap<>();
        for (Group g : groups) {
            if (g.number.isEmpty()) {
                continue;
            }
            String host = null;
            for (String h : hosts) {
                if (g.name.startsWith(h + "-") && (host == null || h.length() > host.length() == longest)) {
                    host = h;
                }
            }
            if (host == null) {
                return null;
            }
            found.put(g, host);
        }
        for (Group[] two : ofTwoJvms) {
            if (found.get(two[0]).equals(found.get(two[1]))) {
                return null;
            }
        }
        return found;
    }

    /**
     * The end the two names have in common, from a dash on ({@code -Users}), when what stands in front of it in both can
     * be a host, which has no space in it; else "".
     */
    private static String shared(String a, String b) {
        int same = 0;
        while (same < Math.min(a.length(), b.length()) - 1
                && a.charAt(a.length() - 1 - same) == b.charAt(b.length() - 1 - same)) {
            same++;
        }
        int dash = a.indexOf('-', a.length() - same);
        return dash < 0 || hasSpace(a, dash) || hasSpace(b, b.length() - (a.length() - dash)) ? "" : a.substring(dash);
    }

    private static boolean hasSpace(String s, int before) {
        int space = s.indexOf(' ');
        return space >= 0 && space < before;
    }
}
