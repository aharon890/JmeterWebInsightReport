package com.jmeterwebinsightreport.core.parser;

import com.jmeterwebinsightreport.core.stats.LiveStatisticsEngine;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Says, for every transaction's row of a results file, whether the rows after it are its steps: a first reading of the
 * whole file, for {@link TransactionRows} to nest the rows by in the second.
 *
 * <p>A transaction with a parent sample has its row written before its steps' and one without after them; when its steps'
 * rows are not in the file (saved without sub-results), one with a parent sample holds nothing either. What tells:
 * <ol>
 *   <li>The row itself. JMeter adds the latencies of the steps up in a transaction without a parent sample alone
 *       ({@code TransactionController.sampleOccurred}), and gives the response code of the first failed step to one with a
 *       parent sample alone ({@code TransactionSampler.addSubSamplerResult}): the other one has 0 and no code.</li>
 *   <li>The rows beside it on its thread, by their times. When the last request before it ran inside it, that was a step,
 *       and the ones that follow are none. When the next request begins well inside it, that is one.</li>
 *   <li>Its own numbers. With a parent sample its number of steps, failed steps, bytes and elapsed time are those of the
 *       next rows added up, to the last digit. So rows that do not add up are not its steps. This needs no IdleTime.</li>
 *   <li>For what is still open (steps that took no time, or one transaction right around another): the nearest row of the
 *       same transaction that was sure. The same is the same name in the same thread group between the same two rows, as a
 *       name can be used for both kinds; without one, the name.</li>
 * </ol>
 * The rest is {@link Kind#NOT_KNOWN}: the file can be read either way. So is every transaction that seems to hold the next
 * rows, in a file without the idle times where more transactions lack their steps than have them: it was saved without
 * sub-results.
 *
 * <p>Each row is decided by itself or by its neighbours, so a file cut short does not turn the others over. Nor does the end
 * of a run, which can cut off a transaction in each thread. JMeter writes that one without its message, as many a request, and
 * before its steps' rows (C-0808). So the rows from such a one on wait until their thread wrote one that began after its end,
 * or ended, and a finished transaction inside it is decided for itself alone. A second run written to a file that was cut short
 * can turn others over: its first row on a thread then seems to follow a transaction whose steps were cut off, and so to prove
 * that it held nothing. Where the second run begins is not looked for.
 *
 * <p>What the end of its thread cut off is found as well ({@link CutOff}): it holds every row after its own on its thread, also a
 * step of no time that begins in the millisecond in which it ends (F-860).
 *
 * <p>Times are compared with a millisecond to spare, by which JMeter's clock may step back or forth between two samples.
 * When they are further apart than that, the clock was set or two threads wrote under one name, and only the numbers
 * count. All that is remembered is bounded, but for four bits a row, and for the open ones of more places than
 * {@link #PLACES_REMEMBERED} their line and name, and the rows that may be cut off.
 *
 * <p>One instance per file, fed every row in file order from the first transaction's on.
 */
final class TransactionKinds {

    /** What a transaction's row has to do with the rows of its thread that follow it. */
    enum Kind {
        /** It generated a parent sample, and its steps' rows follow it. */
        HOLDS_THE_NEXT,
        /** Its steps' rows came before it, or are not in the file. */
        HOLDS_NOTHING,
        /** The file can be read either way. */
        NOT_KNOWN,
        /** The end of its thread cut it off: whatever its thread wrote after its row ran inside it. */
        HOLDS_THE_REST
    }

    /** One row of the file, with what JMeter wrote about it. */
    static final class Row {
        /** The number of its line in the file. */
        final int line;
        final String thread;
        final String label;
        final int threads;
        final String code;
        final boolean success;
        final long start;
        final long end;
        final long elapsed;
        final long latency;
        final long bytes;
        /** The N of a transaction's row. One of none is a sample like any other: nothing can be inside it. */
        private final int steps;
        private final boolean transaction;
        /** Whether it is a transaction's in which nothing ran. */
        private final boolean ranNothing;
        private int failing;
        private boolean noPause;
        /** What the row says by itself: only a transaction without a parent sample is written so, or only one with. */
        private boolean saysNone;
        private boolean saysParent;
        /** So is a failed one without a code, unless its first failed step had none either. */
        private final boolean failedWithoutACode;
        /** So does JMeter write a transaction that was cut off. So does it a request whose server or sampler says none. */
        private final boolean withoutAMessage;
        /** Whether its type of data was saved and is empty. */
        private boolean withoutADataType;
        /** Whether it may be such a transaction, by the rows after it on its thread. */
        private boolean mayBeCutOff;
        /** Whether no row on its thread began after its end. */
        private boolean endsItsThread;

        /** For a transaction's row: of its thread, the last request before it, and the label of the row before it. */
        private Row requestBefore;
        private boolean noRequestBefore;
        private String labelBefore;
        /** Whether its steps stand neither before its row nor after it. */
        private boolean lacksSteps;
        /** Whether it may have run inside a transaction whose row came right after it. Then its steps are among that one's. */
        private boolean mayBeAStep;

        @SuppressWarnings("checkstyle:ParameterNumber")
        Row(int line, String thread, String label, String message, String code, boolean success, int threads,
                long start, long end, long elapsed, long idle, long latency, long bytes) {
            this.line = line;
            this.thread = thread;
            this.label = label;
            this.threads = threads;
            this.code = code;
            this.success = success;
            this.start = start;
            this.end = end;
            this.elapsed = elapsed;
            this.latency = latency;
            this.bytes = bytes;
            this.steps = TransactionRows.childrenIn(message);
            this.transaction = steps > 0;
            this.ranNothing = !transaction && message != null && message.startsWith(TransactionRows.MARKER);
            this.failedWithoutACode = !success && code.isEmpty();
            this.withoutAMessage = !transaction && (message == null || message.isEmpty());
            if (transaction) {
                failing = TransactionRows.failingIn(message);
                noPause = idle <= 0;
                saysNone = latency > 0 || success && code.isEmpty();
                saysParent = !success && !code.isEmpty();
            }
        }

        Row withDataType(String dataType) {
            withoutADataType = dataType != null && dataType.isEmpty();
            return this;
        }

        /** JMeter writes such a one with neither message, type of data nor latency. Nearly every request has one of them. */
        private boolean mayBeCutOffByTheEnd() {
            return withoutAMessage && (withoutADataType && latency == 0 || hasNoEnd());
        }

        private boolean saysItself() {
            return saysNone || saysParent;
        }

        /** JMeter gave it no end, so its time is 0 minus its start: only a transaction that was cut off can be so. */
        private boolean hasNoEnd() {
            return LiveStatisticsEngine.hasNoEnd(start, elapsed);
        }

        /** Whether the other row's sample, written before this one, may have run inside this one. This needs no end. */
        private boolean mayHold(Row other) {
            return start <= other.start + CLOCK_MILLIS && elapsed >= other.elapsed;
        }

        /** Whether this may be a transaction that was cut off, and the other row's sample ran inside it. */
        private boolean mayBeAround(Row other) {
            return mayBeCutOff && isAround(other);
        }

        private boolean isAround(Row other) {
            return start <= other.start + CLOCK_MILLIS && end >= other.end - CLOCK_MILLIS;
        }
    }

    private static final long CLOCK_MILLIS = 1;
    /** So far do two samples lie apart when the clock stepped twice: at the end of a run, and in its first second. */
    private static final long TWO_READINGS = 2;
    private static final long FIRST_SECOND = 1_000;
    private static final int PLACES_REMEMBERED = 10_000;
    private static final int ATTEMPTS_AT_ONCE = 32;
    /** What cannot be the clock's millisecond weighs as much as so many that can. */
    static final int BY_MORE_THAN_THE_CLOCK = 3;
    private static final int TIMES_AS_MANY = 4;
    /** For how many rows of a thread an overlap leaves the order of its rows in doubt. */
    private static final int ROWS_IN_DOUBT = 50;
    /** How many rows of a thread wait at most for the one that began after the first of them ended. */
    private static final int ROWS_HELD = 100;

    private final boolean startsKnown;
    private final boolean endsKnown;
    private Map<String, ThreadRows> threads = new HashMap<>();
    private Map<String, ThreadRows> earlierThreads = new HashMap<>();
    private int rowsRemembered;
    /** Whether a thread that has written nothing yet, as far as remembered, may have written something. */
    private boolean someForgotten;

    /** When the first sample of the file started. */
    private long started = Long.MAX_VALUE;

    private final Order order = new Order();
    private final FirstSubResults firstSubResults = new FirstSubResults();
    private final BitSet sayingThemselves = new BitSet();
    private final Set<String> names = new HashSet<>();
    private final BitSet holding = new BitSet();
    private final BitSet notKnown = new BitSet();
    /** How many more transactions have their steps after their row than lack them. Only asked without the idle times. */
    private long moreWithSteps;
    private final Map<Place, Place> places = new HashMap<>();
    private final Map<String, Name> kindsOfNames = new HashMap<>();
    private final List<Left> withoutAPlace = new ArrayList<>();
    private final List<CutOff> cutOffs = new ArrayList<>();
    private final BitSet holdingTheRest = new BitSet();

    /**
     * @param idleTimes    whether the file has the IdleTime column: a transaction's pauses, which its elapsed leaves out
     * @param stampIsStart whether a row's time stamp is its start, or its end
     */
    TransactionKinds(boolean idleTimes, boolean stampIsStart) {
        startsKnown = idleTimes || stampIsStart;
        endsKnown = idleTimes || !stampIsStart;
    }

    /** Rows went by that were not read. */
    void skipped() {
        someForgotten = true;
    }

    void read(Row row) {
        if (row.transaction) {
            names.add(row.label);
            sayingThemselves.set(row.line, row.saysItself());
        }
        order.read(row);
        started = Math.min(started, row.start);
        if (row.thread.isEmpty()) {
            return;
        }
        ThreadRows thread = threadOf(row.thread);
        thread.cutOffs.removeIf(cutOff -> !cutOff.isLeftOpenBy(row));
        if (row.mayBeCutOffByTheEnd() && thread.cutOffs.size() < ROWS_HELD) {
            thread.cutOffs.add(new CutOff(row));
        }
        thread.held.addLast(row);
        while (!thread.held.isEmpty() && (!thread.held.peekFirst().withoutAMessage || thread.held.size() > ROWS_HELD
                || row.start > thread.held.peekFirst().end + TWO_READINGS)) {
            wentOn(thread);
        }
    }

    /**
     * The thread wrote a row that began after its first one held ended. So that one was a request, or a transaction that the
     * end of the run cut off, and the row is the next run's in this file. Then a step follows the transaction inside it.
     */
    private void wentOn(ThreadRows thread) {
        Row row = thread.held.removeFirst();
        if (row.withoutAMessage && endsKnown) {
            boolean transaction = false;
            for (Row after : thread.held) {
                if (after.start > row.end || transaction && !after.transaction) {
                    row.mayBeCutOff = after.start <= row.end && isWrittenLikeOneThatWasCutOff(row);
                    break;
                }
                transaction |= after.transaction;
            }
        }
        take(thread, row);
    }

    /** The thread wrote nothing more: a transaction that was cut off is one after whose end nothing on its thread began. */
    private void ended(ThreadRows thread) {
        long last = Long.MIN_VALUE;
        boolean request = false;
        boolean aStepAfterATransaction = false;
        for (Iterator<Row> rows = thread.held.descendingIterator(); rows.hasNext();) {
            Row row = rows.next();
            row.endsItsThread = last <= row.end + TWO_READINGS;
            row.mayBeCutOff = row.endsItsThread && aStepAfterATransaction && isWrittenLikeOneThatWasCutOff(row);
            last = Math.max(last, row.start);
            request |= !row.transaction;
            aStepAfterATransaction |= row.transaction && request;
        }
        while (!thread.held.isEmpty()) {
            take(thread, thread.held.removeFirst());
        }
        thread.attempts.forEach(this::notTried);
        thread.attempts.clear();
        thread.cutOffs.removeIf(cutOff -> !cutOff.hasAStep);
        cutOffs.addAll(thread.cutOffs);
        thread.cutOffs.clear();
    }

    /**
     * JMeter writes a transaction that was cut off without its message and with the code of its last step. That has none when
     * it is a Java Request as JMeter gives it, or a transaction in which nothing had run yet. Such a request looks the same,
     * so then the name has to say that it is a transaction.
     */
    private boolean isWrittenLikeOneThatWasCutOff(Row row) {
        return row.withoutAMessage && (!row.code.isEmpty() || hasTheNameOfAParentSample(row));
    }

    /** The next row of the thread, once it is known what it can be. */
    private void take(ThreadRows thread, Row row) {
        if (!row.transaction && thread.transaction == null && thread.request != null) {
            firstSubResults.read(thread.request, row);
        }
        if (thread.isASubResult(row, firstSubResults)) {
            thread.request = row;
            return;
        }
        thread.overlaps(row);
        if (thread.transaction != null) {
            next(thread, thread.transaction, row);
            thread.transaction = null;
        }
        for (Iterator<Attempt> attempts = thread.attempts.iterator(); attempts.hasNext();) {
            Attempt attempt = attempts.next();
            attempt.add(row);
            if (attempt.failed || attempt.isDone()) {
                attempts.remove();
                tried(attempt);
            }
        }
        if (row.transaction) {
            row.requestBefore = thread.request;
            row.noRequestBefore = thread.request == null && !thread.mayHaveOne;
            row.labelBefore = thread.label;
            thread.transaction = row;
        } else {
            thread.request = row;
        }
        thread.label = row.label;
        if (!endsKnown) {
            mayHoldTheOnesBefore(thread, row);
        }
    }

    /** The rows after the transaction's are its steps, by their times or as they add up. */
    private void seenWithSteps(Row transaction) {
        moreWithSteps += transaction.lacksSteps ? 0 : 1;
    }

    /** Neither the rows before the transaction's nor those after it are its steps. */
    private void seenWithoutSteps(Row transaction) {
        if (!endsKnown && !transaction.lacksSteps && !transaction.mayBeAStep && nothingRanInItBefore(transaction)) {
            transaction.lacksSteps = true;
            moreWithSteps--;
        }
    }

    /**
     * A transaction without a parent sample inside one with it has its row right before that one's, and its steps are among
     * those of that one, after it. So it does not lack them.
     */
    private void mayHoldTheOnesBefore(ThreadRows thread, Row row) {
        if (!row.transaction) {
            thread.transactions.clear();
            return;
        }
        boolean itsStepsCameBefore = row.saysNone || ranItsRequest(row);
        while (!itsStepsCameBefore && !thread.transactions.isEmpty() && row.mayHold(thread.transactions.peekLast())) {
            Row inside = thread.transactions.removeLast();
            inside.mayBeAStep = true;
            moreWithSteps += inside.lacksSteps ? 1 : 0;
        }
        thread.transactions.addLast(row);
        if (thread.transactions.size() > ROWS_HELD) {
            thread.transactions.removeFirst();
        }
    }

    private ThreadRows threadOf(String name) {
        if (++rowsRemembered > TransactionRows.ROWS_REMEMBERED) {
            rowsRemembered = 1;
            forget(earlierThreads);
            earlierThreads = threads;
            threads = new HashMap<>();
        }
        ThreadRows thread = threads.get(name);
        if (thread == null) {
            thread = earlierThreads.remove(name);
            if (thread == null) {
                thread = new ThreadRows(someForgotten);
            }
            threads.put(name, thread);
        }
        return thread;
    }

    /** The rows after some transactions did not come to an end: those that came say nothing of them. */
    private void forget(Map<String, ThreadRows> some) {
        someForgotten |= !some.isEmpty();
        for (ThreadRows thread : some.values()) {
            ended(thread);
        }
    }

    private void notTried(Attempt attempt) {
        if (attempt.times == Times.IN_DOUBT) {
            decide(attempt.transaction.line, Kind.NOT_KNOWN);
        } else {
            open(attempt.transaction, attempt.first, 0);
        }
    }

    /** The row after a transaction's on its thread: it may be the transaction's first step. */
    private void next(ThreadRows thread, Row transaction, Row row) {
        long startsLater = row.start - transaction.start;
        long endsEarlier = transaction.end - row.end;
        boolean inside = row.start < transaction.end - CLOCK_MILLIS;
        boolean itsStepsCameBefore = transaction.saysNone || ranItsRequest(transaction);
        if (inside && itsStepsCameBefore) {
            order.stepsOnBothSides();
        }
        if (thread.doubtful > 0 && !transaction.saysItself()) {
            if (startsLater >= 0 && row.start < transaction.end && nothingRanInItBefore(transaction)) {
                attempt(thread, transaction, row, Times.IN_DOUBT);
            } else {
                decide(transaction.line, Kind.NOT_KNOWN);
            }
            return;
        }
        boolean after = endsKnown && row.start > transaction.end + CLOCK_MILLIS;
        boolean before = startsKnown && startsLater < -CLOCK_MILLIS;
        boolean outlasts = endsKnown && endsEarlier < -CLOCK_MILLIS || row.elapsed > transaction.elapsed + CLOCK_MILLIS;
        boolean isAroundIt = row.transaction && !transaction.saysParent && endsKnown && endsEarlier < -CLOCK_MILLIS;
        boolean hasAnotherCode = row.transaction && row.failedWithoutACode && !transaction.code.isEmpty();
        if (row.saysNone || transaction.success && !row.success || hasAnotherCode || after || before || isAroundIt
                || itsStepsCameBefore) {
            sure(transaction, row, Kind.HOLDS_NOTHING);
        } else if (inside && outlasts && (!row.transaction || transaction.saysParent)) {
            // It began in the transaction's time and ended after it. One thread does that only when the clock was set
            attempt(thread, transaction, row, Times.APART);
        } else if (transaction.failedWithoutACode) {
            attempt(thread, transaction, row, Times.FIT);
        } else if (!row.transaction || transaction.saysParent) {
            if (inside) {
                seenWithSteps(transaction);
                sure(transaction, row, Kind.HOLDS_THE_NEXT);
            } else {
                attempt(thread, transaction, row, Times.FIT);
            }
        } else if (inside && (startsKnown && startsLater > CLOCK_MILLIS || endsKnown && endsEarlier > CLOCK_MILLIS)) {
            seenWithSteps(transaction);
            sure(transaction, row, Kind.HOLDS_THE_NEXT);
        } else {
            attempt(thread, transaction, row, Times.FIT);
        }
    }

    /**
     * Whether the last request before the transaction's row ran inside it: only one without a parent sample comes after it.
     * What looks like such a request can be a transaction around this one that was cut off.
     */
    private boolean ranItsRequest(Row transaction) {
        Row request = transaction.requestBefore;
        return request != null && request.end > transaction.start + CLOCK_MILLIS && canHaveRun(transaction, request)
                && !request.mayBeAround(transaction);
    }

    /**
     * Whether the transaction ran in one that was cut off, and so has a parent sample as that one has: with one its row comes
     * before its steps'. The others of its name must not say otherwise.
     */
    private boolean isInOneThatWasCutOff(Row transaction) {
        Row around = transaction.requestBefore;
        return around != null && around.endsItsThread && around.mayBeAround(transaction) && hasTheNameOfAParentSample(around)
                && byName(groupOf(transaction.thread), transaction.label) != Kind.HOLDS_NOTHING;
    }

    private boolean canHaveRun(Row transaction, Row request) {
        return (!startsKnown || request.start >= transaction.start - CLOCK_MILLIS)
                && (!endsKnown || request.end <= transaction.end + CLOCK_MILLIS)
                && request.elapsed <= transaction.elapsed + CLOCK_MILLIS && request.bytes <= transaction.bytes
                && (request.success || transaction.failing > 0);
    }

    /** Whether the last request before the transaction's row cannot have been a step of it. */
    private boolean nothingRanInItBefore(Row transaction) {
        Row request = transaction.requestBefore;
        return transaction.noRequestBefore || request != null && !canHaveRun(transaction, request);
    }

    private void attempt(ThreadRows thread, Row transaction, Row first, Times times) {
        if (thread.attempts.size() == ATTEMPTS_AT_ONCE) {
            notTried(thread.attempts.remove(0));
        }
        thread.attempts.add(new Attempt(transaction, first, times));
    }

    /** The next rows added up to what the transaction's row says, or they did not. */
    private void tried(Attempt attempt) {
        Row transaction = attempt.transaction;
        Row first = attempt.first;
        boolean notByChance = transaction.elapsed > 0 || transaction.bytes > 0;
        if (!attempt.failed && attempt.times == Times.FIT && notByChance) {
            seenWithSteps(transaction);
        }
        if (attempt.times == Times.IN_DOUBT) {
            // Its neighbours are in doubt too, so it says nothing of the others
            decide(transaction.line, !attempt.failed && notByChance ? Kind.HOLDS_THE_NEXT : Kind.NOT_KNOWN);
        } else if (attempt.failed && attempt.times == Times.APART) {
            // The next row may be another thread's, so it says nothing of the others. A transaction that says itself that it
            // had a parent sample still had one: its steps come later, or are not in the file
            decide(transaction.line, transaction.saysParent ? Kind.NOT_KNOWN : Kind.HOLDS_NOTHING);
        } else if (attempt.failed && attempt.byTheTimeAlone && !endsKnown && first.transaction) {
            // The time left over can be a pause at the end of one with its timers included: only IdleTime tells
            open(transaction, first, 0);
        } else if (attempt.failed) {
            sure(transaction, first, Kind.HOLDS_NOTHING);
        } else if (isInOneThatWasCutOff(transaction)) {
            // Its thread ended in that one, so this says nothing of the others
            decide(transaction.line, Kind.HOLDS_THE_NEXT);
        } else if (attempt.fitsByTwoReadings) {
            // That can be the clock's or not, so it is no proof of either kind
            open(transaction, first, 0);
        } else if (transaction.saysParent) {
            sure(transaction, first, Kind.HOLDS_THE_NEXT);
        } else if (first.transaction) {
            // One is inside the other, and they took the same time: the one that began first or ended last is the outer
            long longer = first.start - transaction.start + (endsKnown && startsKnown ? transaction.end - first.end : 0);
            if (attempt.aStepWaited || attempt.times == Times.FIT && transaction.steps > 1 && notByChance) {
                sure(transaction, first, Kind.HOLDS_THE_NEXT);
            } else {
                open(transaction, first, attempt.times == Times.FIT ? Long.signum(longer) : 0);
            }
        } else {
            open(transaction, first, leaning(transaction, first));
        }
    }

    /** How much speaks for a parent sample, above 0, or against one, when both can be. */
    private int leaning(Row transaction, Row first) {
        if (nothingRanInItBefore(transaction)) {
            return BY_MORE_THAN_THE_CLOCK;
        }
        Row before = transaction.requestBefore;
        int leaning = 0;
        if (before != null && startsKnown && !before.mayBeAround(transaction)) {
            leaning += before.start < transaction.start ? 1 : before.end > transaction.start ? -1 : 0;
        }
        if (endsKnown) {
            leaning += first.start < transaction.end ? 1 : first.start > transaction.end ? -1 : 0;
        }
        return leaning;
    }

    private Place placeOf(Row transaction, Row next) {
        Place place = new Place(groupOf(transaction.thread), transaction.label, transaction.labelBefore, next.label);
        Place known = places.get(place);
        if (known == null && places.size() < PLACES_REMEMBERED) {
            places.put(place, place);
            known = place;
        }
        return known;
    }

    static String groupOf(String thread) {
        int end = thread.lastIndexOf('-');
        return end < 0 ? thread : thread.substring(0, end);
    }

    /** A transaction's name in its thread group, then in the whole file, as far as remembered. */
    private List<Name> namesOf(String group, String label, boolean add) {
        List<Name> found = new ArrayList<>(2);
        for (String key : List.of(group + '\n' + label, label)) {
            Name name = kindsOfNames.get(key);
            if (name == null && add && kindsOfNames.size() < 2 * PLACES_REMEMBERED) {
                name = new Name();
                kindsOfNames.put(key, name);
            }
            if (name != null) {
                found.add(name);
            }
        }
        return found;
    }

    /** Without the idle times the row is also remembered together with the transaction after it. */
    private List<Name> namesOf(Row transaction, Row next) {
        List<Name> found = namesOf(groupOf(transaction.thread), transaction.label, true);
        if (!endsKnown && next.transaction) {
            found.addAll(namesOf(groupOf(transaction.thread), bothLabels(transaction.label, next.label), true));
        }
        return found;
    }

    private static String bothLabels(String label, String next) {
        return label + '\n' + next;
    }

    private void sure(Row transaction, Row next, Kind kind) {
        if (kind == Kind.HOLDS_THE_NEXT) {
            holding.set(transaction.line);
        } else {
            seenWithoutSteps(transaction);
        }
        Place place = placeOf(transaction, next);
        if (place != null) {
            place.sure(transaction.line, kind);
        }
        for (Name name : namesOf(transaction, next)) {
            name.holds |= kind == Kind.HOLDS_THE_NEXT;
            name.holdsNothing |= kind == Kind.HOLDS_NOTHING;
        }
    }

    private void open(Row transaction, Row next, int leaning) {
        Place place = placeOf(transaction, next);
        if (place == null) {
            withoutAPlace.add(new Left(transaction.line, groupOf(transaction.thread), transaction.label));
        } else {
            place.open(transaction.line, leaning);
            place.beforeATransaction |= next.transaction;
        }
        for (Name name : namesOf(transaction, next)) {
            name.leaning.add(leaning);
        }
    }

    /** The whole file was read. */
    void done() {
        forget(earlierThreads);
        forget(threads);
        for (Place place : places.keySet()) {
            place.close();
        }
        for (Left transaction : withoutAPlace) {
            decide(transaction.line, byName(transaction.group(), transaction.label()));
        }
        withoutAPlace.clear();
        places.clear();
        if (!endsKnown && moreWithSteps < 0) {
            // It was saved without sub-results: what looks like a step does so by chance. The next row's time decides
            notKnown.or(holding);
            holding.clear();
        }
        if (order.isByTheStarts()) {
            BitSet byTheOrder = (BitSet) holding.clone();
            byTheOrder.andNot(sayingThemselves);
            holding.andNot(byTheOrder);
            notKnown.or(byTheOrder);
        } else {
            for (CutOff cutOff : cutOffs) {
                if (cutOff.row.hasNoEnd() || hasTheNameOfAParentSample(cutOff.row)) {
                    holdingTheRest.set(cutOff.row.line);
                    cutOff.transactionsInside.forEach(line -> decide(line, Kind.HOLDS_THE_NEXT));
                }
            }
        }
        cutOffs.clear();
    }

    private void decide(int line, Kind kind) {
        holding.set(line, kind == Kind.HOLDS_THE_NEXT);
        notKnown.set(line, kind == Kind.NOT_KNOWN);
    }

    /** Whether the transactions of that name read so far had a parent sample. */
    private boolean hasTheNameOfAParentSample(Row row) {
        return names.contains(row.label) && byName(groupOf(row.thread), row.label) == Kind.HOLDS_THE_NEXT;
    }

    private Kind byName(String group, String label) {
        for (Name name : namesOf(group, label, false)) {
            Kind kind = name.kind();
            if (kind != Kind.NOT_KNOWN) {
                return kind;
            }
        }
        return Kind.NOT_KNOWN;
    }

    /** The kind of the transaction's row on the line given. */
    Kind of(int line) {
        if (holdingTheRest.get(line)) {
            return Kind.HOLDS_THE_REST;
        }
        return notKnown.get(line) ? Kind.NOT_KNOWN : holding.get(line) ? Kind.HOLDS_THE_NEXT : Kind.HOLDS_NOTHING;
    }

    /** Every label a transaction's row carries anywhere in the file. */
    Set<String> names() {
        return names;
    }

    /** Of which rows named after the request before them it is a part, once the whole file was read. */
    FirstSubResults firstSubResults() {
        return firstSubResults;
    }

    /** Of how many transactions, and of how many requests, the rows after them can be read either way. */
    int notKnown() {
        return notKnown.cardinality() + firstSubResults.notKnown();
    }

    /**
     * In which order the rows of the file stand. JMeter writes a row when its sample ends, so with several threads the time
     * stamps, their starts, go back. In a file that was sorted by them they never do, and the ends go back instead, or a
     * transaction stands amid its steps. There a transaction's row comes before its steps, with a parent sample or without,
     * and rows that follow it prove nothing.
     */
    private static final class Order {
        private long lastStart = Long.MIN_VALUE;
        private boolean startsGoBack;
        private Row endedLast;
        private boolean endsGoBack;
        private boolean stepsOnBothSides;

        void read(Row row) {
            if (startsGoBack) {
                return;
            }
            startsGoBack = row.start < lastStart;
            lastStart = row.start;
            if (row.threads != 0 && !row.thread.startsWith(TransactionRows.DOWNLOAD_THREAD)) {
                if (endedLast == null || row.end > endedLast.end) {
                    endedLast = row;
                } else {
                    endsGoBack |= row.end < endedLast.end - CLOCK_MILLIS && !row.thread.equals(endedLast.thread);
                }
            }
        }

        /** A transaction's row had steps before it and after it. JMeter writes them all before it, or all after it. */
        void stepsOnBothSides() {
            stepsOnBothSides = true;
        }

        boolean isByTheStarts() {
            return !startsGoBack && (endsGoBack || stepsOnBothSides);
        }
    }

    /** An open transaction of which no more than that is remembered. */
    private record Left(int line, String group, String label) {
    }

    /**
     * A row that may be a transaction's which the end of its thread cut off, while nothing its thread wrote after it says
     * otherwise. JMeter writes such a one when it stops the thread, and the thread begins nothing after that. So every
     * request after its row ran inside it and ended with it, give or take two readings of the clock. A finished transaction
     * among them had a parent sample as well; one after the last of them has none and is around it, as its row is written when
     * it ends. The name has to say that it is a transaction, unless JMeter gave it no end: then nothing else can be so.
     */
    private static final class CutOff {
        private final Row row;
        private boolean hasAStep;
        /** Whether a transaction around it was finished since: its thread went on if it writes one more request. */
        private boolean isOver;
        /** The lines of the finished transactions inside it, and of those since its last request. */
        private final List<Integer> transactionsInside = new ArrayList<>(0);
        private final List<Integer> transactionsSince = new ArrayList<>(0);

        CutOff(Row row) {
            this.row = row;
        }

        /** The thread wrote this row next. */
        boolean isLeftOpenBy(Row next) {
            if (next.transaction) {
                transactionsSince.add(next.line);
                isOver |= next.saysNone;
                return next.start <= row.end + TWO_READINGS;
            }
            hasAStep = true;
            transactionsInside.addAll(transactionsSince);
            transactionsSince.clear();
            return !isOver && next.end <= row.end + TWO_READINGS;
        }
    }

    /** What the times of a transaction's next row say of it. */
    private enum Times {
        /** They are those of its first step, or can be. */
        FIT,
        /** It cannot have run in the transaction by them, as the clock was set, or it is another thread's. */
        APART,
        /** Nothing: requests of this thread overlapped a few rows ago. */
        IN_DOUBT
    }

    /** What is remembered of a thread. */
    private static final class ThreadRows {
        /** Its last request, or the last sub-result of it. */
        private Row request;
        /** Whether it may have run one that is not remembered. */
        private final boolean mayHaveOne;
        private String label = "";
        /** Above 0 when two of its last requests overlapped: then two threads wrote under its name. */
        private int doubtful;
        /** The transaction's row just read, until the next row. */
        private Row transaction;
        private final List<Attempt> attempts = new ArrayList<>(2);
        /** The transactions since the last row of another kind, but for those inside one that came after them. */
        private final Deque<Row> transactions = new ArrayDeque<>(2);
        /** The rows from one without a message on, until its thread went on after it or ended. */
        private final Deque<Row> held = new ArrayDeque<>(4);
        /** Those of its rows that may be a transaction which the end of the thread cut off, the outermost first. */
        private final List<CutOff> cutOffs = new ArrayList<>(0);
        /** While there are attempts: the request whose sub-results may come next. */
        private TransactionRows.Request sampled;

        ThreadRows(boolean mayHaveOne) {
            this.mayHaveOne = mayHaveOne;
        }

        void overlaps(Row row) {
            doubtful--;
            if (!row.transaction && request != null && row.start < request.end - CLOCK_MILLIS && row.end > request.start + CLOCK_MILLIS
                    && !(request.withoutAMessage && request.isAround(row)) && TransactionRows.numberOf(row.label) < 0) {
                doubtful = ROWS_IN_DOUBT;
            }
        }

        /**
         * Only looked at while an attempt counts the rows: elsewhere a sub-result says the same as its request.
         *
         * @param firsts what the file says of them up to this row
         */
        boolean isASubResult(Row row, FirstSubResults firsts) {
            if (row.transaction || attempts.isEmpty() && transaction == null) {
                sampled = null;
                return false;
            }
            if (sampled != null) {
                TransactionRows.Request request = sampled.request();
                if (row.threads == 0 && request.threads > 0) {
                    return true;
                }
                TransactionRows.Request its = TransactionRows.holding(sampled, row.label, row.start, row.end, row.threads,
                        firsts);
                if (its != null) {
                    sampled = its.take(row.label, row.start, row.end, row.threads);
                    return true;
                }
                if (row.start < request.realEnd && row.end <= request.realEnd + CLOCK_MILLIS
                        && TransactionRows.numberOf(row.label) >= 0) {
                    return true;
                }
            }
            sampled = new TransactionRows.Request(row.thread, row.label, row.threads, null, null, row.start, row.end, true);
            return false;
        }
    }

    /** The next rows of a transaction's thread, added up as if they were its steps. */
    private final class Attempt {
        final Row transaction;
        final Row first;
        final Times times;
        private final Deque<Sum> sums = new ArrayDeque<>(2);
        private boolean failed;
        /**
         * Whether a step inside the first row, itself a transaction, has a latency. The one around it has none, and would
         * have the step's if it were one without a parent sample inside the first row's.
         */
        private boolean aStepWaited;
        /** Whether it failed only because the steps took less time than the transaction. */
        private boolean byTheTimeAlone;
        /** Whether a step lay further outside than the clock's millisecond. */
        private boolean fitsByTwoReadings;

        Attempt(Row transaction, Row first, Times times) {
            this.transaction = transaction;
            this.first = first;
            this.times = times;
            sums.addLast(new Sum(transaction, times));
        }

        boolean isDone() {
            return sums.isEmpty();
        }

        void add(Row row) {
            Sum its = sums.peekLast();
            if (!endsKnown && (row.transaction || row.ranNothing)
                    && sums.stream().anyMatch(sum -> sum.transaction.label.equals(row.label))) {
                // One of the same name is rather the next one than a step
                seenWithoutSteps(transaction);
            }
            aStepWaited |= its.transaction == first && !row.transaction && row.latency > 0;
            failed = !its.add(row) || row.saysNone;
            fitsByTwoReadings |= its.outside > CLOCK_MILLIS;
            if (row.transaction) {
                sums.addLast(new Sum(row, times));
            }
            while (!failed && !sums.isEmpty() && sums.peekLast().steps == 0) {
                Sum done = sums.removeLast();
                failed = !done.isItsTransactions();
                byTheTimeAlone = failed && done.fitsButForTheTime();
            }
        }
    }

    /**
     * What is left of a transaction's own numbers after the steps read so far. It failed with the response code of the first
     * step that did; an assertion of its own on the "sub-samples" may have failed more of them after it was counted.
     */
    private final class Sum {
        private final Row transaction;
        private final Times times;
        private int steps;
        private int failing;
        private boolean itsCode;
        private long elapsed;
        private long bytes;
        private long end;
        /** How far outside the transaction a step lay. */
        private long outside;

        Sum(Row transaction, Times times) {
            this.transaction = transaction;
            this.times = times;
            steps = transaction.steps;
            failing = transaction.failing;
            elapsed = transaction.elapsed;
            bytes = transaction.bytes;
        }

        /** Whether the row can be a step. */
        boolean add(Row row) {
            steps--;
            if (!row.success) {
                failing--;
                itsCode |= row.code.equals(transaction.code);
            }
            elapsed -= row.elapsed;
            bytes -= row.bytes;
            end = row.end;
            if (times == Times.FIT) {
                outside = Math.max(outside, startsKnown ? transaction.start - row.start : 0);
                outside = Math.max(outside, endsKnown ? row.end - transaction.end : 0);
            }
            return (row.success || !transaction.success) && elapsed >= 0 && bytes >= 0
                    && outside <= (transaction.start < started + FIRST_SECOND ? TWO_READINGS : CLOCK_MILLIS);
        }

        /** Whether the steps read are all of the transaction. */
        boolean isItsTransactions() {
            return fitsButForTheTime() && (elapsed == 0 || transaction.noPause && canHaveTimers());
        }

        /** Whether they are, whatever time is left over. */
        boolean fitsButForTheTime() {
            return failing <= 0 && (itsCode || transaction.failing == 0) && bytes == 0;
        }

        /** With its timers included a transaction took from its start to the end of its last step. */
        private boolean canHaveTimers() {
            return times == Times.APART || times == Times.FIT && Math.abs(transaction.end - end) <= CLOCK_MILLIS;
        }
    }

    /**
     * What the rows say that are not sure: one began a millisecond before the other where all was over within that
     * millisecond. JMeter reads its clock anew every 5 seconds, so it is seldom the clock's, unless it is told to read it
     * for every sample; then as many lean either way, and they say nothing.
     */
    static final class Leaning {
        private long towards;
        private long against;

        void add(int leaning) {
            towards += Math.max(0, leaning);
            against += Math.max(0, -leaning);
        }

        boolean isAgainst() {
            return against > towards;
        }

        Kind kind() {
            return towards > TIMES_AS_MANY * against ? Kind.HOLDS_THE_NEXT
                    : against > TIMES_AS_MANY * towards ? Kind.HOLDS_NOTHING : Kind.NOT_KNOWN;
        }
    }

    /** What the sure rows of a transaction's name say. */
    private static final class Name {
        private boolean holds;
        private boolean holdsNothing;
        private final Leaning leaning = new Leaning();

        Kind kind() {
            if (holds != holdsNothing) {
                return holds ? Kind.HOLDS_THE_NEXT : Kind.HOLDS_NOTHING;
            }
            return holds ? Kind.NOT_KNOWN : leaning.kind();
        }
    }

    /** Where in the test plan a transaction is: its thread group, its name, and the rows beside its own. */
    private final class Place {
        private final String group;
        private final String label;
        private final String before;
        private final String after;
        private Kind lastSure;
        private int lastSureLine;
        /** The lines of the open ones since. */
        private int[] open = new int[4];
        private int opened;
        /** Whether the next row of an open one was a transaction's. */
        private boolean beforeATransaction;
        private final Leaning leaning = new Leaning();

        Place(String group, String label, String before, String after) {
            this.group = group;
            this.label = label;
            this.before = before;
            this.after = after;
        }

        void open(int line, int leaning) {
            if (opened == open.length) {
                open = Arrays.copyOf(open, opened * 2);
            }
            open[opened++] = line;
            this.leaning.add(leaning);
        }

        /** The nearest one that is sure decides the open ones. */
        void sure(int line, Kind kind) {
            for (int i = 0; i < opened; i++) {
                boolean thisOne = lastSure == null || line - open[i] < open[i] - lastSureLine;
                decide(open[i], thisOne ? kind : lastSure);
            }
            opened = 0;
            lastSure = kind;
            lastSureLine = line;
        }

        void close() {
            if (opened > 0) {
                Kind kind = lastSure;
                if (kind == null) {
                    kind = leaning.kind();
                }
                if (kind == Kind.NOT_KNOWN) {
                    kind = byName(group, label);
                    if (kind == Kind.HOLDS_NOTHING && beforeATransaction && !endsKnown) {
                        // One of that name without a parent sample can be around this one with it, so only those before the
                        // same transaction tell
                        kind = byName(group, bothLabels(label, after));
                    }
                }
                for (int i = 0; i < opened; i++) {
                    decide(open[i], kind);
                }
            }
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof Place && label.equals(((Place) other).label) && before.equals(((Place) other).before)
                    && after.equals(((Place) other).after) && group.equals(((Place) other).group);
        }

        @Override
        public int hashCode() {
            return 31 * (31 * (31 * label.hashCode() + before.hashCode()) + after.hashCode()) + group.hashCode();
        }
    }
}
