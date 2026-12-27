package com.jmeterwebinsightreport.core.stats;

import com.jmeterwebinsightreport.core.model.SecondRun;

import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * Whether a results file holds more than one run, one written behind the other, as JMeter does with {@code -l} on a file
 * that is there (F-859).
 *
 * <p>A long pause looks the same, so a silence alone says nothing. What one run cannot do is the sign: JMeter gives every
 * thread a number once, and a thread that ended does not start again. So the threads that have samples both before and
 * after a silence were running all through it, and the samples next to it must count at least as many
 * ({@code allThreads}). A second run starts again from the first thread, after the first run's threads ended one by one:
 * more threads come back than were counted.
 *
 * <p>It is said only when it is certain for one JMeter. Not seen are a second run of one user, one that starts all its users
 * at once behind a run that was killed, and one of another plan: the rows of these are those of a pause. Nothing is said of
 * a file whose threads go back in time or have two samples at one moment: it holds JMeters that ran side by side, each with
 * a count of its own. Two of these whose threads never met are still called two runs, and so is a run whose setUp or
 * tearDown group has a main one's name, as JMeter numbers the groups of each part from 1.
 */
final class SecondRunFinder {

    /** JMeter takes longer than this to start. */
    static final long SHORTEST_SILENCE_MS = 1000;
    /** The longest ones are kept: the time between two runs is among them. */
    private static final int MOST_SILENCES = 10_000;
    private static final int LOOKED_AT = 1000;
    private static final int MOST_THREADS = 100_000;

    private static final class OneThread {
        final String computer;
        final String name;
        /** Its group's name with a remote host in front, and that with the group's number: {@code 10.0.0.1:1099-Users 1}. */
        private final String groupName;
        final String group;
        /** Its number in its JVM, {@code 1-3}. */
        final String number;
        long firstEnd = Long.MAX_VALUE;
        long lastStart = Long.MIN_VALUE;
        /** Its latest sample that is no part of another one. */
        private long sampleStart = Long.MIN_VALUE;
        private long sampleEnd = Long.MIN_VALUE;

        OneThread(String computer, String name, int dash) {
            this.computer = computer;
            this.name = name;
            this.group = name.substring(0, dash);
            this.groupName = name.substring(0, name.lastIndexOf(' ', dash));
            this.number = name.substring(groupName.length() + 1);
        }

        /**
         * @return whether the sample is of another JMeter than the thread's latest one, as a thread runs one at a time: it
         * ended before that one began, or each ran for more than a tick of the clock without the other, and both together
         */
        boolean isOfAnotherJMeter(long start, long end) {
            firstEnd = Math.min(firstEnd, end);
            lastStart = Math.max(lastStart, start);
            if (start >= sampleStart && end <= sampleEnd) {
                return false;
            }
            boolean another = end < sampleStart
                    || start > sampleStart + EnginesByName.TICK_MS && start + EnginesByName.TICK_MS < sampleEnd
                            && end > sampleEnd + EnginesByName.TICK_MS;
            sampleStart = start;
            sampleEnd = end;
            return another;
        }

        /**
         * What stands in front of the last dash before its group's first space, where JMeter puts a remote host:
         * {@code 10.0.0.1:1099} of {@code 10.0.0.1:1099-Users 1}, or "".
         */
        String front() {
            int space = groupName.indexOf(' ');
            int dash = (space < 0 ? groupName : groupName.substring(0, space)).lastIndexOf('-');
            return dash < 0 ? "" : groupName.substring(0, dash);
        }
    }

    private static final class Row {
        final OneThread thread;
        final long end;
        final int count;
        final boolean ofItsGroup;

        Row(OneThread thread, long end, int count, boolean ofItsGroup) {
            this.thread = thread;
            this.end = end;
            this.count = count;
            this.ofItsGroup = ofItsGroup;
        }
    }

    private static final class Silence {
        long from;
        long to;
        /** The rows next to it that name a thread and count the running ones, or null. */
        final Row before;
        Row after;

        Silence(long from, long to, Row before) {
            this.from = from;
            this.to = to;
            this.before = before;
        }

        long length() {
            return to - from;
        }
    }

    private final Map<String, OneThread> threads = new HashMap<>();
    /** By their beginning. They never overlap. */
    private final TreeMap<Long, Silence> silences = new TreeMap<>();
    private Silence withoutARowAfter;
    private Row last;
    private long lastEnd = Long.MIN_VALUE;
    /** Too many threads to keep, or several JMeters side by side. */
    private boolean gaveUp;

    /**
     * A row of a results file, in the file's order.
     *
     * @param count the running threads JMeter counted when the sample ended, or 0 when the row does not say
     * @param end when it ended, its pauses included
     * @param hostname the row's Hostname, or null
     * @param ofItsGroup the count is of the thread's group alone (JMeter's grpThreads)
     */
    synchronized void add(int count, long start, long end, String hostname, String threadName, boolean ofItsGroup) {
        if (gaveUp || end < start) {
            return;
        }
        if (lastEnd != Long.MIN_VALUE && start - lastEnd >= SHORTEST_SILENCE_MS) {
            withoutARowAfter = new Silence(lastEnd, start, last);
            silences.put(lastEnd, withoutARowAfter);
            if (silences.size() > 2 * MOST_SILENCES) {
                silences.values().retainAll(new HashSet<>(longest(MOST_SILENCES)));
            }
        } else if (start < lastEnd) {
            // Written when it ended, so a long sample can fill what looked like a silence
            notSilent(start, end);
        }
        lastEnd = Math.max(lastEnd, end);

        int dash = EnginesByName.dashOfJMetersName(threadName);
        if (dash < 0) {
            return;
        }
        String computer = hostname == null ? "" : hostname;
        OneThread thread = threads.computeIfAbsent(computer + '\n' + threadName, k -> new OneThread(computer, threadName, dash));
        if (thread.isOfAnotherJMeter(start, end) || threads.size() > MOST_THREADS) {
            clear();
            gaveUp = true;
            return;
        }
        if (count > 0) {
            Row row = new Row(thread, end, count, ofItsGroup);
            if (withoutARowAfter != null) {
                withoutARowAfter.after = row;
                withoutARowAfter = null;
            }
            if (last == null || end >= last.end) {
                last = row;
            }
        }
    }

    /** What is left of the silences a sample ran in: of each, the longer end. */
    private void notSilent(long start, long end) {
        Map.Entry<Long, Silence> entry = silences.lowerEntry(end);
        while (entry != null && entry.getValue().to > start) {
            Silence silence = silences.remove(entry.getKey());
            if (start - silence.from >= silence.to - end) {
                silence.to = start;
            } else {
                silence.from = end;
            }
            if (silence.length() >= SHORTEST_SILENCE_MS) {
                silences.put(silence.from, silence);
            }
            entry = silences.lowerEntry(entry.getKey());
        }
    }

    private List<Silence> longest(int most) {
        return silences.values().stream().sorted(Comparator.comparingLong(Silence::length).reversed()).limit(most)
                .collect(Collectors.toList());
    }

    synchronized void clear() {
        threads.clear();
        silences.clear();
        withoutARowAfter = null;
        last = null;
        lastEnd = Long.MIN_VALUE;
        gaveUp = false;
    }

    /** What the rows show at the longest silence that has the sign, or null. */
    synchronized SecondRun find() {
        if (silences.isEmpty()) {
            return null;
        }
        long[] firstEnds = threads.values().stream().mapToLong(t -> t.firstEnd).sorted().toArray();
        long[] lastStarts = threads.values().stream().mapToLong(t -> t.lastStart).sorted().toArray();
        Boolean several = null;
        for (Silence silence : longest(LOOKED_AT)) {
            int onBothSides = upTo(firstEnds, silence.from) - upTo(lastStarts, silence.to - 1);
            if (onBothSides <= Math.min(countOf(silence.before), countOf(silence.after))) {
                continue;
            }
            if (several == null) {
                several = areOfSeveralEngines();
            }
            SecondRun before = look(silence, silence.before, false, several);
            SecondRun after = look(silence, silence.after, true, several);
            if (before != null || after != null) {
                return after == null || before != null && before.getCounted() <= after.getCounted() ? before : after;
            }
        }
        return null;
    }

    private static int countOf(Row row) {
        return row == null ? Integer.MAX_VALUE : row.count;
    }

    /** How many of the sorted times are {@code time} or earlier. */
    private static int upTo(long[] times, long time) {
        int at = Arrays.binarySearch(times, time);
        if (at < 0) {
            return -at - 1;
        }
        while (at < times.length && times[at] == time) {
            at++;
        }
        return at;
    }

    /**
     * Whether more threads ran when {@code row} ended than it counted: they had ended a sample by then, and began another
     * one after it. A thread that ended while it ran is none of them: a file sorted by its time stamps has that one's row
     * behind it.
     */
    private SecondRun look(Silence silence, Row row, boolean after, boolean severalEngines) {
        if (row == null) {
            return null;
        }
        Map<String, OneThread> running = new TreeMap<>();
        for (OneThread t : threads.values()) {
            boolean onBothSides = t.firstEnd <= silence.from && t.lastStart >= silence.to;
            boolean atTheRow = t == row.thread || (after ? t.lastStart >= row.end : t.firstEnd <= row.end);
            boolean counted = t.computer.equals(row.thread.computer)
                    && (!row.ofItsGroup && !severalEngines || t.group.equals(row.thread.group));
            if (onBothSides && atTheRow && counted) {
                // By number: "setUp Thread Group 1-1" and "Thread Group 1-1" can be of two parts of one run
                running.merge(t.number, t, (a, b) -> a.name.compareTo(b.name) <= 0 ? a : b);
            }
        }
        return running.size() <= row.count ? null : new SecondRun(silence.from, silence.to, running.size(),
                running.values().iterator().next().name, row.count, after);
    }

    /**
     * Groups with different names in front of a dash ({@code 10.0.0.1:1099-Browse 1} and {@code 10.0.0.2:1099-Buy 2}) can be
     * of several engines, each with a count of its own, whatever their numbers are. Only the threads of one group are held
     * against a count then. One JMeter's groups can have such names as well: of these a second run may be missed, and never
     * one said that is none.
     */
    private boolean areOfSeveralEngines() {
        return threads.values().stream().map(OneThread::front).filter(front -> !front.isEmpty()).distinct().limit(2).count() > 1;
    }
}
