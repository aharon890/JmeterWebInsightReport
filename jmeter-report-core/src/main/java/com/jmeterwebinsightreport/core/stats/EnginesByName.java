package com.jmeterwebinsightreport.core.stats;

import com.jmeterwebinsightreport.core.stats.ActiveThreads.Counts;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * The engines behind the rows of a results file, where their samples prove that there are several (F-290).
 *
 * <p>JMeter puts the host it was given with {@code -R} in front of a remote thread's name
 * ({@code 10.0.0.1:1099-Users 1-3}). A name alone says nothing, though: a group may be called anything, and a script
 * may rename its threads for every sample ({@code user7-Users 1-3}, on one JMeter). What one JMeter cannot do is the proof:
 * <ul>
 * <li><b>One thread, two samples side by side.</b> A JVM numbers its groups and their threads, and a thread runs one sample
 * at a time. Two samples of one number ({@code 1-3}) under two names, each running for a while without the other, are of
 * two threads, so of two JVMs.
 * <li><b>More threads than {@code allThreads}.</b> Of the threads that have a sample running at one moment, the first one
 * to finish it reads a counter that holds them all. When more threads run than any of their rows counts, they are of more
 * than one JVM. A file without that column ({@code grpThreads} alone counts one group) proves nothing in this way.
 * </ul>
 * A request's sub-results are its own thread's, and are left out. A proof must be seen again and again ({@link Sightings}),
 * as a computer's clock may step back between two samples.
 *
 * <p>With the proof, what stands in front of the part that two names share is their hosts. The engines are added up when
 * every thread falls to one of them and every two that ran together are proven; else the run has no number. Without the
 * proof there is one engine. So a file with too few samples to show it (a very short run, rare and quick requests, or
 * pauses where each engine runs a group of its own) reads the busiest engine's count: only the Hostname column, or the
 * listener, tells then.
 *
 * <p>One script can still pass for several engines: one that gives its threads numbers of its own in JMeter's form
 * ({@code north-Shop 1-4}), each used by one thread at a time, and as many behind each name as JMeter has threads. The
 * count is then too high, by as many threads again for each further name.
 */
final class EnginesByName {

    /** With more names than these, a script gives them: none is a host's, and only {@code allThreads} proves anything. */
    private static final int MOST_GROUPS = 1000;
    private static final int MOST_THREADS = 50_000;
    /**
     * The proof is looked for in five seconds at a time, in all of them or in every 2nd, 4th, 8th ... When only a few of
     * them are left and their samples are still too many, each keeps those that run at one of the moments looked at, and
     * those moments go further apart: as far as still gives four different seconds of the five.
     */
    private static final long WINDOW_MS = 5000;
    private static final int FEWEST_WINDOWS = 4;
    private static final int MOST_SAMPLES = 100_000;
    private static final long LONGEST_SAMPLE_MS = 3600_000;
    /** No round number, or requests in step with the clock would always be looked at in the same moment of theirs. */
    private static final long LOOK_EVERY_MS = 90;
    private static final long LOOK_SELDOM_MS = 16 * LOOK_EVERY_MS;
    private static final int MOST_PARTNERS = 100;
    /** JMeter writes a request's sub-results right after it, with a few rows of other threads between them. */
    private static final int ROWS_BETWEEN = 20;
    /** Two times of one JVM may differ by this much from what they should be: rounded, or read at a tick of the clock. */
    private static final long ROUNDED_MS = 2;
    private static final long TICK_MS = 20;
    /** Two samples run side by side when it is for a tenth of their time: a small step of the clock cannot look like it. */
    private static final int SHARE = 10;
    /** bzm - Parallel Controller: the parent thread's name stands in front, and {@code allThreads} counts the parent alone. */
    private static final Pattern THREAD_OF_A_THREAD = Pattern.compile("\\d-\\d+ - ");

    private final ActiveThreads.Moments moments;
    /** By the name in front of the threads' numbers ({@code host-Users 1}). */
    private final Map<String, Group> groups = new HashMap<>();
    private int threads;
    private boolean tooManyNames;
    private final Deque<Row> lastRequests = new ArrayDeque<>();
    private final Map<Long, List<Sample>> windows = new HashMap<>();
    private long every = 1;
    /** 0 while the windows keep all their samples; else they keep what runs at one of the looks, so many ms apart. */
    private long lookEvery;
    private int samples;
    private int mostSamples = MOST_SAMPLES;

    private static final class Group {
        final String name;
        final String number;
        final Counts counts = new Counts();
        final Map<Integer, OneThread> threads = new HashMap<>();

        Group(String name, String number) {
            this.name = name;
            this.number = number;
        }
    }

    /** A request, to know its sub-results by. */
    private static final class Row {
        final String label;
        final long start;
        final long end;

        Row(String label, long start, long end) {
            this.label = label;
            this.start = start;
            this.end = end;
        }

        /** The other one lies within this one's time, whether the stamps are starts or ends. */
        boolean holds(Row other, long clock) {
            return start - clock <= other.start && other.end <= end + clock
                    || start - (end - start) - clock <= other.start - (other.end - other.start) && other.start <= start + clock;
        }

        /** Within its time, give or take a tick of the clock, and called "label-0", as JMeter calls a sub-result. */
        boolean hasSubResult(Row other) {
            return holds(other, TICK_MS) && other.label.startsWith(label + "-")
                    && isNumber(other.label, other.label.lastIndexOf('-') + 1, other.label.length());
        }
    }

    private static final class OneThread {
        final Group group;
        /** Its number in its JVM, {@code 1-3}. */
        final String number;
        long firstStart = Long.MAX_VALUE;
        long lastEnd = Long.MIN_VALUE;
        Row request;

        OneThread(Group group, int number) {
            this.group = group;
            this.number = group.number + "-" + number;
        }
    }

    private static final class Sample {
        static final Comparator<Sample> BY_START = Comparator.<Sample>comparingLong(s -> s.start)
                .thenComparingLong(s -> s.elapsed).thenComparing(s -> s.thread.number).thenComparing(s -> s.thread.group.name);
        final OneThread thread;
        final long start;
        final long elapsed;
        final int count;

        Sample(OneThread thread, long start, long elapsed, int count) {
            this.thread = thread;
            this.start = start;
            this.elapsed = elapsed;
            this.count = count;
        }

        long share() {
            return Math.max(ROUNDED_MS, elapsed / SHARE);
        }

        /** At one of the window's looks, with its stamp as its start or as its end. */
        boolean runsAtALook(long window, long lookEvery) {
            long begin = window * WINDOW_MS;
            for (long from : new long[]{start, start - elapsed}) {
                long look = begin - Math.floorDiv(Math.min(0, begin - from), lookEvery) * lookEvery;
                if (look <= from + elapsed && look < begin + WINDOW_MS) {
                    return true;
                }
            }
            return false;
        }
    }

    /**
     * The seconds a proof was seen in. JMeter reads the computer's clock again every five seconds. A sample keeps the clock
     * it began with, so after a step back a thread's next sample may begin before its last one ended, by as much as the
     * step. That counts for something only when the samples are shorter than ten steps ({@link #SHARE}): for a tick, in the
     * first tenths of a second after it. So it takes three different seconds of five, or five of the whole run by more
     * than a tick.
     */
    private static final class Sightings {
        private final TreeSet<Long> seconds = new TreeSet<>();
        private final Set<Long> byMoreThanATick = new TreeSet<>();

        void add(long time, boolean moreThanATick) {
            seconds.add(time / 1000);
            if (moreThanATick) {
                byMoreThanATick.add(time / 1000);
            }
        }

        boolean prove() {
            if (byMoreThanATick.size() >= 5) {
                return true;
            }
            List<Long> in = new ArrayList<>(seconds);
            for (int i = 2; i < in.size(); i++) {
                if (in.get(i) - in.get(i - 2) < 5) {
                    return true;
                }
            }
            return false;
        }
    }

    EnginesByName(ActiveThreads.Moments moments) {
        this.moments = moments;
    }

    void add(int count, long start, long end, String threadName, String label, boolean unbroken, boolean ofItsGroup) {
        int dash = dashOfJMetersName(threadName);
        if (dash < 0) {
            return;
        }
        int space = threadName.lastIndexOf(' ', dash);
        int number = Integer.parseInt(threadName.substring(dash + 1));
        OneThread thread;
        if (tooManyNames) {
            thread = new OneThread(new Group(threadName.substring(0, space), threadName.substring(space + 1, dash)), number);
        } else {
            Group group = groups.computeIfAbsent(threadName.substring(0, dash),
                    k -> new Group(k.substring(0, space), k.substring(space + 1)));
            thread = group.threads.computeIfAbsent(number, n -> {
                threads++;
                return new OneThread(group, n);
            });
            moments.add(group.counts, count, start, end);
            thread.firstStart = Math.min(thread.firstStart, start);
            thread.lastEnd = Math.max(thread.lastEnd, end);
        }
        if (unbroken && end > start && end - start <= LONGEST_SAMPLE_MS && !isASubResult(thread, new Row(label, start, end))) {
            keep(new Sample(thread, start, end - start, count == 0 || ofItsGroup ? Integer.MAX_VALUE : count));
        }
        if (groups.size() > MOST_GROUPS || threads > MOST_THREADS) {
            tooManyNames = true;
            moments.forget(groups.values().stream().map(g -> g.counts).collect(Collectors.toList()));
            groups.clear();
            threads = 0;
        }
    }

    /**
     * The dash in front of the thread's number in a name of JMeter's form, {@code <group> <its number>-<the thread's number>};
     * -1 for any other name, which says nothing of its engine.
     */
    static int dashOfJMetersName(String threadName) {
        int dash = threadName == null ? -1 : threadName.lastIndexOf('-');
        int space = dash < 0 ? -1 : threadName.lastIndexOf(' ', dash);
        return space < 0 || !isNumber(threadName, space + 1, dash) || !isNumber(threadName, dash + 1, threadName.length())
                || threadName.contains(" - ") && THREAD_OF_A_THREAD.matcher(threadName).find() ? -1 : dash;
    }

    /** The request it belongs to is there already: its thread's last one, or one of the last rows. */
    private boolean isASubResult(OneThread thread, Row row) {
        if (thread.request != null && thread.request.holds(row, 0)) {
            return true;
        }
        thread.request = row;
        for (Row request : lastRequests) {
            if (request.hasSubResult(row)) {
                return true;
            }
        }
        lastRequests.addFirst(row);
        if (lastRequests.size() > ROWS_BETWEEN) {
            lastRequests.removeLast();
        }
        return false;
    }

    private static boolean isNumber(String s, int from, int to) {
        for (int i = from; i < to; i++) {
            if (s.charAt(i) < '0' || s.charAt(i) > '9') {
                return false;
            }
        }
        return from < to && to - from < 10;
    }

    /** In every window it may have run in: the stamp is its start, or its end in a file that was written so. */
    private void keep(Sample s) {
        long last = Math.floorDiv(s.start + s.elapsed, WINDOW_MS);
        for (long w = Math.floorDiv(s.start - s.elapsed, WINDOW_MS); w <= last; w++) {
            if (Math.floorMod(w, every) == 0 && (lookEvery == 0 || s.runsAtALook(w, lookEvery))) {
                windows.computeIfAbsent(w, k -> new ArrayList<>()).add(s);
                samples++;
            }
        }
        while (samples > mostSamples) {
            keepFewer();
        }
    }

    /** How many samples it holds, one for each window. */
    int samples() {
        return samples;
    }

    private void keepFewer() {
        if (windows.keySet().stream().filter(w -> Math.floorMod(w, 2 * every) == 0).count() >= FEWEST_WINDOWS) {
            every *= 2;
            windows.keySet().removeIf(w -> Math.floorMod(w, every) != 0);
        } else if (lookEvery < LOOK_SELDOM_MS) {
            lookEvery = Math.max(LOOK_EVERY_MS, 2 * lookEvery);
            windows.replaceAll((w, kept) -> kept.stream().filter(s -> s.runsAtALook(w, lookEvery)).collect(Collectors.toList()));
        } else {
            // They all run at the same time, so there are no more of them than threads
            mostSamples *= 2;
        }
        samples = windows.values().stream().mapToInt(List::size).sum();
    }

    /**
     * The engines, one or several, or null when there are several and the rows cannot be told apart.
     *
     * @param all the counts of every row
     */
    List<Counts> engines(Counts all) {
        List<Counts> one = List.of(all);
        if (groups.size() < 2 && !tooManyNames) {
            return one;
        }
        Evidence seen = new Evidence();
        boolean moreThanCounted = seen.moreThanCounted();
        if (tooManyNames) {
            return moreThanCounted ? null : one;
        }
        if (!seen.twoThreads.prove() && !moreThanCounted || areAScriptsOwn(seen)) {
            return one;
        }
        Map<Group, String> hosts = hosts(new ArrayList<>(groups.values()), seen.ofTwoJvms());
        if (hosts != null) {
            Map<String, List<Group>> byHost = new TreeMap<>();
            hosts.forEach((group, host) -> byHost.computeIfAbsent(host, k -> new ArrayList<>()).add(group));
            List<List<Group>> engines = new ArrayList<>(byHost.values());
            List<Counts> counts = engines.stream().map(EnginesByName::countsOf).collect(Collectors.toList());
            boolean each = true;
            for (int i = 0; each && i < engines.size(); i++) {
                each = isOneJvm(engines.get(i), counts.get(i).highest(), moreThanCounted);
            }
            if (each && seen.eachTwoThatRanTogether(engines, counts)) {
                return counts;
            }
        }
        // One JVM's threads, each with a name of its own: no more names than it counts
        return !moreThanCounted && threads <= all.highest() ? one : null;
    }

    /** The numbers in the names are not JMeter's: one name has two samples side by side, or more threads than were counted. */
    private boolean areAScriptsOwn(Evidence seen) {
        return seen.oneNameTwice.prove()
                || groups.values().stream().anyMatch(g -> atOnce(g.threads.values()) > g.counts.highest());
    }

    private static Counts countsOf(List<Group> groups) {
        return Counts.of(groups.stream().map(g -> g.counts).collect(Collectors.toList()));
    }

    /** It names no more threads than its rows count, and every one of them where a script could have made up the names. */
    private static boolean isOneJvm(List<Group> engine, int counted, boolean surelySeveral) {
        int named = atOnce(engine.stream().flatMap(g -> g.threads.values().stream()).collect(Collectors.toList()));
        return named == counted || surelySeveral && named < counted;
    }

    /** The most of these threads that were between their first and their last sample at one time. */
    private static int atOnce(Collection<OneThread> threads) {
        long[] ends = threads.stream().mapToLong(t -> t.lastEnd).sorted().toArray();
        long[] starts = threads.stream().mapToLong(t -> Math.min(t.firstStart + TICK_MS, t.lastEnd)).sorted().toArray();
        int most = 0;
        int ended = 0;
        for (int started = 0; started < starts.length; started++) {
            while (ends[ended] <= starts[started] && ended < started) {
                ended++;
            }
            most = Math.max(most, started + 1 - ended);
        }
        return most;
    }

    /** What the kept samples show. */
    private final class Evidence {
        final Map<Set<Group>, Sightings> twoNames = new HashMap<>();
        /** The same over all names: with a name for every user, two of them seldom meet again. */
        final Sightings twoThreads = new Sightings();
        final Sightings oneNameTwice = new Sightings();
        /** With the stamp as the samples' start, and as their end: what one JVM wrote shows nothing in one of the two. */
        final Sightings moreByStart = new Sightings();
        final Sightings moreByEnd = new Sightings();

        Evidence() {
            windows.forEach((window, kept) -> {
                List<Sample> inOrder = new ArrayList<>(kept);
                inOrder.sort(Sample.BY_START);
                if (!tooManyNames) {
                    inOrder.stream().collect(Collectors.groupingBy(s -> s.thread.number)).values().forEach(this::lookForTwoThreads);
                }
                for (long time = window * WINDOW_MS; time < (window + 1) * WINDOW_MS; time += LOOK_EVERY_MS) {
                    lookForMoreThanCounted(inOrder, time, false, moreByStart);
                    lookForMoreThanCounted(inOrder, time, true, moreByEnd);
                }
            });
        }

        /** The groups that cannot be of one engine. */
        List<Group[]> ofTwoJvms() {
            return twoNames.entrySet().stream().filter(e -> e.getValue().prove() || !e.getValue().byMoreThanATick.isEmpty())
                    .map(e -> e.getKey().toArray(new Group[0])).collect(Collectors.toList());
        }

        boolean moreThanCounted() {
            return moreByStart.prove() && moreByEnd.prove();
        }

        boolean eachTwoThatRanTogether(List<List<Group>> engines, List<Counts> counts) {
            for (int i = 0; i < engines.size(); i++) {
                for (int j = i + 1; j < engines.size(); j++) {
                    List<Group> b = engines.get(j);
                    Counts one = counts.get(i);
                    Counts other = counts.get(j);
                    if (Math.min(one.to(), other.to()) - Math.max(one.from(), other.from()) > TICK_MS
                            && engines.get(i).stream().noneMatch(g -> b.stream().anyMatch(h -> twoNames.containsKey(Set.of(g, h))))) {
                        return false;
                    }
                }
            }
            return true;
        }

        private void lookForTwoThreads(List<Sample> ofOneNumber) {
            for (int i = 0; i < ofOneNumber.size(); i++) {
                Sample a = ofOneNumber.get(i);
                for (int j = i + 1; j < Math.min(ofOneNumber.size(), i + MOST_PARTNERS); j++) {
                    Sample b = ofOneNumber.get(j);
                    if (b.start - a.start >= a.elapsed) {
                        break;
                    }
                    long share = Math.min(a.share(), b.share());
                    if (sideBySide(a, b, share)) {
                        boolean moreThanATick = sideBySide(a, b, Math.max(share, TICK_MS));
                        if (a.thread != b.thread) {
                            twoNames.computeIfAbsent(Set.of(a.thread.group, b.thread.group), k -> new Sightings()).add(b.start, moreThanATick);
                            twoThreads.add(b.start, moreThanATick);
                        } else {
                            oneNameTwice.add(b.start, moreThanATick);
                        }
                    }
                }
            }
        }

        private void lookForMoreThanCounted(List<Sample> kept, long time, boolean stampedAtTheEnd, Sightings found) {
            Map<String, List<Sample>> running = new HashMap<>();
            int counted = 0;
            for (Sample s : kept) {
                long start = stampedAtTheEnd ? s.start - s.elapsed : s.start;
                if (start + s.share() < time && time <= start + s.elapsed - s.share()) {
                    running.computeIfAbsent(s.thread.number, k -> new ArrayList<>()).add(s);
                    counted = Math.max(counted, s.count);
                }
            }
            int run = 0;
            for (List<Sample> ofOneNumber : running.values()) {
                run += ofOneNumber.size() == 1 ? 1 : sideBySide(ofOneNumber, stampedAtTheEnd);
            }
            if (run > counted) {
                found.add(time, false);
            }
        }
    }

    /** Both ran for a while without the other, and for a while together, whether the stamps are starts or ends. */
    private static boolean sideBySide(Sample first, Sample second, long clock) {
        long apart = second.start - first.start;
        return apart > Math.abs(first.elapsed - second.elapsed) + clock
                && apart < Math.min(first.elapsed, second.elapsed) - clock;
    }

    /** Of these running samples of one number, each name's a thread, how many are surely of different threads: each begins and ends after the one before. */
    private static int sideBySide(List<Sample> running, boolean stampedAtTheEnd) {
        List<Sample> inOrder = new ArrayList<>(running);
        inOrder.sort(Comparator.comparingLong(s -> stampedAtTheEnd ? s.start - s.elapsed : s.start));
        Set<String> found = new HashSet<>();
        long start = 0;
        long end = 0;
        for (Sample s : inOrder) {
            long from = stampedAtTheEnd ? s.start - s.elapsed : s.start;
            if (found.isEmpty() || from > start + ROUNDED_MS && from + s.elapsed > end + ROUNDED_MS && !found.contains(s.thread.group.name)) {
                found.add(s.thread.group.name);
                start = from;
                end = from + s.elapsed;
            }
        }
        return found.size();
    }

    // ---- the hosts in the names ----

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
