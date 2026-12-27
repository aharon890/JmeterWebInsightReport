package com.jmeterwebinsightreport.core.parser;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Finds, in a results file, the rows that ran inside another row's sample: a Transaction Controller's
 * requests, when it generates a parent sample (B5), and a request's own sub-results (a followed
 * redirect's hops, a page's embedded resources). So {@code -g} nests them as the listener does.
 *
 * <p>A listener in the test plan receives a transaction's parent sample with its children inside it,
 * and the report made during the run nests them: the transaction counts once, its requests are its
 * breakdown. The results file has no hierarchy, and the rebuilt report counted every row — the
 * transaction and its requests both (P11: 450 samples against the run report's 50, campaign F1). Two
 * reports of one run disagreed on every total.
 *
 * <p>The file still says which rows were children, in two facts JMeter writes:
 * <ul>
 *   <li>a transaction row's response message is
 *       {@code Number of samples in transaction : N, number of failing samples : M}
 *       ({@code TransactionSampler}; JMeter's HTML report finds controller rows by the same text,
 *       {@code Sample.isController});</li>
 *   <li>a controller that generates a parent sample has its row written first and its N direct
 *       children right after it, depth first, on its thread ({@code CSVSaveService.saveSubResults});
 *       a controller that does not has its row written after its children, which reached every
 *       listener on their own.</li>
 * </ul>
 * So a transaction row whose thread's next row starts inside the transaction (from its start to its
 * real end, {@code start + elapsed + IdleTime}) generated a parent sample, and its thread's next N
 * rows are its children; a nested transaction row among them brings its own N. Otherwise the next
 * row starts at or after that end and nothing is nested, as nothing was for the listener. A transaction
 * around one request, or around one such transaction, without parent samples, starts and ends with it and
 * its row comes next, so there the time alone would nest the outer row in the inner: a transaction row
 * whose thread's last row ran inside it has had its children, and is nobody's parent sample.
 *
 * <p>A transaction whose steps took 0 ms together, after a pause or not, has its first child at its very
 * end, where the thread's next sampler may start too. There the row before the transaction's tells: when it
 * ended before the transaction began, no child came first, and a row that took no time at that end is one.
 * When it took no time either, in the millisecond the transaction began, it may itself be the child: then the
 * two rows alone do not say, and the transaction is read as the last one of its name was, or else as the last
 * one of any name; before the first of them, as one without a parent sample.
 *
 * <p>A request may have sub-results of its own (redirect hops, embedded resources), inside a
 * transaction or outside one. A listener receives them inside their request; JMeter writes them right
 * after it, depth first, on its thread. Each is a row, and none is a sample of the run or one of the
 * transaction's N, which counts its direct children ({@code TransactionSampler}). Counting them gave a
 * rebuilt report other totals, another error rate and another run id than the run's own, and turned
 * its verdicts. The file says which they are, in two facts that both have to hold:
 * <ul>
 *   <li>the name: JMeter calls them after their request, counted from 0 ({@code SampleResult.storeSubResult}):
 *       "Login-0", "Login-1". A sub-result with sub-results of its own (an embedded resource that was
 *       redirected) had them named before its request took it, so they start again at the same
 *       "Login-0" right after it;</li>
 *   <li>the time: a sub-result starts and ends inside its request ({@code SampleResult.addSubResult}
 *       moves the request's end to its sub-result's), and a thread's next sampler starts at that end or
 *       later. So a sampler the test plan itself named "Login-0" stays a sample of its own. The first
 *       sub-result starts with its request; a later one may lie a millisecond outside it, because JMeter
 *       reads its clock anew every 5 seconds ({@code SampleResult.NanoOffset}) and a request's times and
 *       its sub-result's can come from two readings.</li>
 * </ul>
 * A request that a post-processor renamed ({@code prev.setSampleLabel}) leaves its sub-results the old
 * name; a first one, "-0", that starts before the request's end is taken as the request's by the time alone.
 *
 * <p>JMeter writes the thread's name into a request and its own sub-results, and no deeper
 * ({@code JMeterThread.fillThreadInformation}). A sub-result with sub-results of its own (a redirected
 * picture, a frame with pictures) was made before that: its first row names no thread at all
 * ({@code SampleResult.addRawSubResult}), and the rest name the thread that did the work
 * ({@code SampleResult.addSubResult}), which is a "ResDownload-Thread-5" when the sampler downloads in
 * parallel. All of them count 0 threads, where the request and its own sub-results count the same. So a row
 * without a thread belongs to a sub-result just read that starts with it and holds it, and opens that one's group;
 * a row of another thread belongs to an open group by its name, its time and its 0 threads; and on the request's
 * own thread the count tells the page's next picture from the redirected one's next hop. A file saved without the
 * thread counts leaves the thread's name: only JMeter's own download threads never run a sampler of the plan.
 *
 * <p>A transaction's row is never a request's sub-result, whatever its name: a controller that generates no
 * parent sample has its row written after its requests, starts with the first of them, and a loop's index
 * ("Checkout-${__jm__Orders__idx}") counts from 0 too.
 *
 * <p>JMeter does not name them so in functional mode or with {@code subresults.disable_renaming=true}, and
 * then they cannot be told from the next request: such a row counts as a sample of its own, and inside
 * a transaction it takes a place among the N and leaves the transaction's last request at the top level.
 *
 * <p>A transaction the test end cut off is written without the message: when a thread stops inside
 * one, {@code JMeterThread} ends it once more ({@code doEndTransactionSampler}) without
 * {@code setTransactionDone}, so its row has no "Number of samples" and its requests still follow it.
 * A listener in the plan received that transaction with its requests inside, as it receives any
 * other (E02: 20 such rows with 40 requests; a listener counts 7,224, every row 7,264). So an unmarked
 * row whose name was a parent-sample transaction earlier in the file nests the rows of its thread
 * that start inside its span. Its own count of children is unknown, so the span alone ends it, and
 * the row itself stays a request, as the listener counts it: the message is what says "transaction"
 * on both paths. The names are the whole file's ({@link #TransactionRows(Set)}): a "Stop Thread" on a
 * sampler error cuts a transaction off before any of its name has completed, and its row is then the
 * file's first of that name. A name that never completed anywhere in the file cannot be told from a
 * request.
 *
 * <p>One instance per file, fed every row in file order. Not thread-safe; the parser is single
 * threaded per file.
 */
final class TransactionRows {

    static final String MARKER = "Number of samples in transaction : ";

    /** Per thread: the last transaction row, until its thread's next row says which kind it was. */
    private final Map<String, Pending> pending = new HashMap<>();
    /** Per thread: the parent-sample transactions whose children are still being read, innermost last. */
    private final Map<String, Deque<Open>> open = new HashMap<>();
    /**
     * Per thread: the last request read, or the sub-result being read inside it; or the last transaction that generated
     * no parent sample. Its sub-results' rows come right after it, so a thread that wrote nothing in the last
     * {@link #ROWS_REMEMBERED} rows or more is forgotten: a run may start a new thread for every sample (Open Model
     * Thread Group), and a file may hold millions of them.
     */
    private Map<String, Request> requests = new HashMap<>();
    /** The threads of the rows before those, on their way to being forgotten. */
    private Map<String, Request> earlierRequests = new HashMap<>();
    /** The sub-results among them by their start: one may have a group of its own, whose first row names no thread. */
    private Map<Long, List<Request>> subResults = new HashMap<>();
    private Map<Long, List<Request>> earlierSubResults = new HashMap<>();
    /** The sub-results whose group was opened by such a row, the last one first. */
    private final Deque<Request> openedGroups = new ArrayDeque<>();
    private static final int GROUPS_REMEMBERED = 1_000;
    private int rowsRemembered;
    /** Whether a thread may have been forgotten: one without a row before is then not known to be new. */
    private boolean forgot;
    static final int ROWS_REMEMBERED = 50_000;
    /** What JMeter names the threads that download a page's resources ({@code ResourcesDownloader}). */
    private static final String DOWNLOAD_THREAD = "ResDownload-";
    /** How far outside its request a sub-result may lie, when the two were timed by two readings of the clock. */
    private static final long CLOCK_MILLIS = 1;
    /** Whether a transaction of a name generates a parent sample, as the last row that showed it did. */
    private final Map<String, Boolean> generatesParentSample = new HashMap<>();
    /** The same of the last transaction of any name. */
    private boolean lastGeneratedParentSample;
    /** The names a transaction row carries anywhere in the file: an unmarked row of one was cut off. */
    private final Set<String> parentSampleTransactions = new HashSet<>();

    /** Reading a file with no knowledge of its transaction names beyond the rows already read. */
    TransactionRows() {
        this(java.util.Collections.emptySet());
    }

    /** @param transactionNames every label a transaction row carries anywhere in the file */
    TransactionRows(Set<String> transactionNames) {
        parentSampleTransactions.addAll(transactionNames);
    }
    /** A cut-off transaction's children: as many as start inside its span. */
    private static final int UNTIL_ITS_SPAN_ENDS = -1;

    /** Whose row a row is: a transaction's ({@code transaction}), or a request's sub-result. */
    static final class Nesting {
        final String parent;
        final boolean transaction;
        /** The thread of the parent's row: a sub-result's own row may name another one, or none. */
        final String thread;

        Nesting(String parent, boolean transaction, String thread) {
            this.parent = parent;
            this.transaction = transaction;
            this.thread = thread;
        }
    }

    /**
     * Read one row and say whose child it is.
     *
     * @param thread  the row's threadName; null or empty for the first row of a group inside a sub-result,
     *                and for every row of a file with no such column, where nothing can be nested
     * @param start   when the sample started
     * @param elapsed its elapsed time
     * @param idle    its IdleTime, 0 when the file has no such column
     * @param threads its active threads, below 0 when the file has no such column
     * @return whose child the row is — a parent-sample transaction's, or a request's — or null
     */
    Nesting parentOf(String thread, String label, String message, long start, long elapsed, long idle, int threads) {
        long realEnd = start + Math.max(0, elapsed) + Math.max(0, idle);
        boolean transactionRow = message != null && message.startsWith(MARKER);
        if (thread == null || thread.isEmpty()) {
            return transactionRow || threads > 0 ? null : opensAGroup(label, start, realEnd);
        }
        Request last = lastRequestOf(thread);
        if (!transactionRow) {
            Request request = holding(last, label, start, realEnd, threads, 0);
            if (request == null) {
                request = holding(last, label, start, realEnd, threads, CLOCK_MILLIS);
            }
            // A sampler of the plan, which counts its threads, never goes on with a group, however it is called
            if (request == null && (threads == 0 || threads < 0 && thread.startsWith(DOWNLOAD_THREAD))) {
                request = openedGroupOf(label, start, realEnd);
            }
            if (request != null) {
                Request subResult = request.take(label, start, realEnd, threads);
                requests.put(thread, subResult);
                subResults.computeIfAbsent(start, k -> new ArrayList<>(1)).add(subResult);
                return new Nesting(request.label, false, request.thread);
            }
        }

        Deque<Open> stack = open.computeIfAbsent(thread, k -> new ArrayDeque<>(2));
        while (!stack.isEmpty() && stack.peekLast().left == UNTIL_ITS_SPAN_ENDS && start >= stack.peekLast().realEnd) {
            stack.removeLast();
        }
        // Among a parent sample's children, a transaction row is one that generated a parent sample too: the others
        // reached every listener by themselves, before
        boolean childrenCameFirst = transactionRow && stack.isEmpty() && last != null && last.ranInside(start, realEnd);
        Pending transaction = pending.remove(thread);
        if (transaction != null && !childrenCameFirst && transaction.holds(start, realEnd,
                generatesParentSample.getOrDefault(transaction.label, lastGeneratedParentSample))) {
            stack.addLast(new Open(transaction.label, transaction.children, transaction.start, transaction.realEnd));
            if (transaction.children != UNTIL_ITS_SPAN_ENDS) {
                parentSampleTransactions.add(transaction.label);
                learned(transaction.label, true);
            }
        } else if (transaction != null && transaction.children != UNTIL_ITS_SPAN_ENDS) {
            // It generated no parent sample, and may be the last child of this one, which then generated none either
            last = Request.transaction(thread, transaction.label, transaction.start, transaction.realEnd);
            childrenCameFirst = transactionRow && stack.isEmpty() && last.ranInside(start, realEnd);
        }

        String parent = null;
        Open outermost = stack.peekFirst();
        if (outermost != null) {
            Open innermost = stack.peekLast();
            parent = innermost.label;
            if (innermost.left != UNTIL_ITS_SPAN_ENDS && --innermost.left == 0) {
                stack.removeLast();
            }
        }

        int children = childrenIn(message);
        if (childrenCameFirst) {
            learned(label, false);
            requests.put(thread, Request.transaction(thread, label, start, realEnd));
        } else if (children > 0) {
            boolean mayHaveHadThem = parent == null && (last != null ? !last.endedBefore(start) : forgot);
            pending.put(thread, new Pending(label, start, realEnd, children, mayHaveHadThem));
        } else {
            // Cut off at the test end, or a request named like a transaction: only a transaction's
            // children start inside its span, so the next row of the thread tells them apart
            boolean mayBeATransaction = parentSampleTransactions.contains(label);
            if (mayBeATransaction) {
                pending.put(thread, new Pending(label, start, realEnd, UNTIL_ITS_SPAN_ENDS, true));
            }
            requests.put(thread, new Request(thread, label, threads, null, null, start, realEnd, !mayBeATransaction,
                    outermost == null ? start : outermost.start, outermost == null ? realEnd : outermost.realEnd));
        }
        if (stack.isEmpty()) {
            open.remove(thread);
        }
        return parent == null ? null : new Nesting(parent, true, thread);
    }

    private void learned(String transaction, boolean parentSample) {
        generatesParentSample.put(transaction, parentSample);
        lastGeneratedParentSample = parentSample;
    }

    /**
     * A row that names no thread: the first of a group inside a sub-result, which starts with it. When two threads'
     * sub-results began in one millisecond, it may be either's, and the group of both is open: the rest of it names
     * a thread or has its own time.
     */
    private Nesting opensAGroup(String label, long start, long realEnd) {
        List<Request> mayBeIts = new ArrayList<>(2);
        for (Map<Long, List<Request>> read : List.of(earlierSubResults, subResults)) {
            for (Request subResult : read.getOrDefault(start, List.of())) {
                if (subResult.opensWith(label, realEnd)) {
                    mayBeIts.add(subResult);
                }
            }
        }
        // The last one read whose group is not open yet: a group's rows come right after its own
        Request its = null;
        for (Request subResult : mayBeIts) {
            if (its == null || its.opened || !subResult.opened) {
                its = subResult;
            }
        }
        for (Request subResult : mayBeIts) {
            if (!subResult.opened) {
                subResult.open(label);
                openedGroups.addFirst(subResult);
            }
        }
        while (openedGroups.size() > GROUPS_REMEMBERED) {
            openedGroups.removeLast();
        }
        return its == null ? null : new Nesting(its.label, false, its.thread);
    }

    /** The open group a row of a thread that wrote no request of its own goes on with, or null. */
    private Request openedGroupOf(String label, long start, long realEnd) {
        int number = numberOf(label);
        String names = Request.nameBefore(label, number);
        if (number < 1 || names == null) {
            return null;
        }
        for (Iterator<Request> groups = openedGroups.iterator(); groups.hasNext();) {
            Request group = groups.next();
            if (group.readOn) {
                groups.remove();
            } else if (names.equals(group.names) && start >= group.start - CLOCK_MILLIS
                    && realEnd <= group.realEnd + CLOCK_MILLIS) {
                return group.from(number);
            }
        }
        return null;
    }

    /** 5 of "Page-5", or -1. */
    private static int numberOf(String label) {
        int from = label == null ? 0 : label.length();
        while (from > 0 && Character.isDigit(label.charAt(from - 1))) {
            from--;
        }
        if (from == 0 || label.length() == from || label.length() - from > 9 || label.charAt(from - 1) != '-') {
            return -1;
        }
        return Integer.parseInt(label.substring(from));
    }

    /** The innermost request, from {@code last} outwards, whose next sub-result the row is; or null. */
    private static Request holding(Request last, String label, long start, long realEnd, int threads, long outside) {
        Request request = last;
        while (request != null && !(request.holds(label, start, realEnd, outside) && request.mayCount(threads))) {
            request = request.outer;
        }
        return request;
    }

    /** What the thread's last row left to nest under, taken out: the caller puts back what the next row may nest under. */
    private Request lastRequestOf(String thread) {
        if (++rowsRemembered > ROWS_REMEMBERED) {
            rowsRemembered = 1;
            forgot = forgot || !earlierRequests.isEmpty();
            earlierRequests = requests;
            requests = new HashMap<>();
            earlierSubResults = subResults;
            subResults = new HashMap<>();
        }
        Request last = requests.remove(thread);
        if (last == null) {
            last = earlierRequests.remove(thread);
        }
        if (last != null) {
            last.readOn = true;
        }
        return last;
    }

    /** The threads with a request still remembered. */
    int threadsRemembered() {
        return requests.size() + earlierRequests.size();
    }

    /** The N of "Number of samples in transaction : N, ...", or 0 for a row that is no transaction. */
    static int childrenIn(String message) {
        if (message == null || !message.startsWith(MARKER)) {
            return 0;
        }
        int from = MARKER.length();
        int to = from;
        while (to < message.length() && Character.isDigit(message.charAt(to))) {
            to++;
        }
        if (to == from || to - from > 9) {
            return 0;
        }
        return Integer.parseInt(message.substring(from, to));
    }

    /** A request, or a sub-result of one, with what its own sub-results' rows would look like. */
    private static final class Request {
        /** The thread it ran on, by its request's row. */
        final String thread;
        /** The request this one is a sub-result of, or null. */
        final Request outer;
        final String label;
        final int threads;
        /** What the sub-results beside it are named after, or null for a request. */
        final String besideNames;
        final long start;
        final long realEnd;
        /** The time of the sample a listener received it in: its own, its request's or its transaction's. */
        final long sampleStart;
        final long sampleEnd;
        /** Whether a first sub-result of any name is its own, by the time alone. */
        final boolean mayBeRenamed;
        /** What its sub-results are named after, once the first was read. */
        String names;
        /** The number of the next one, and the threads the first one counted. */
        int next;
        int firstThreads;
        /** Whether its first sub-result's row named no thread, and could be another thread's. */
        boolean opened;
        /** Whether its thread wrote another row since. */
        boolean readOn;
        private static final int NO_SUB_RESULTS = -1;

        @SuppressWarnings("checkstyle:ParameterNumber")
        Request(String thread, String label, int threads, Request outer, String besideNames, long start, long realEnd,
                boolean mayBeRenamed, long sampleStart, long sampleEnd) {
            this.thread = thread;
            this.outer = outer;
            this.label = label;
            this.threads = threads;
            this.besideNames = besideNames;
            this.start = start;
            this.realEnd = realEnd;
            this.mayBeRenamed = mayBeRenamed;
            this.sampleStart = sampleStart;
            this.sampleEnd = sampleEnd;
        }

        /** A transaction that generated no parent sample: a row that has no sub-results. */
        static Request transaction(String thread, String label, long start, long realEnd) {
            Request row = new Request(thread, label, 0, null, null, start, realEnd, false, start, realEnd);
            row.next = NO_SUB_RESULTS;
            return row;
        }

        /** Whether its sample's time lies inside the one given, and took some: one that took none lies in both its neighbours. */
        boolean ranInside(long from, long to) {
            return sampleStart >= from && sampleEnd > from && sampleEnd <= to;
        }

        /** Whether its sample was over when the one that starts then began: not in the same millisecond throughout. */
        boolean endedBefore(long from) {
            return sampleStart < from && sampleEnd <= from;
        }

        /**
         * Whether the row, the next of its thread, is this request's next sub-result.
         *
         * @param outside how far outside this request it may lie, unless it is the first
         */
        boolean holds(String row, long rowStart, long rowEnd, long outside) {
            String after = nameBefore(row, next);
            if (after == null) {
                return false;
            }
            if (names != null) {
                return after.equals(names) && hasRoomFor(rowStart, rowEnd, outside);
            }
            // The first starts with its request: one at the request's end is the thread's next sampler, unless the
            // request itself took no time
            if (rowStart < start || rowStart >= realEnd && (start < realEnd || rowEnd > realEnd)) {
                return false;
            }
            return after.equals(label) || after.equals(besideNames) || mayBeRenamed && rowStart < realEnd;
        }

        /**
         * Whether a sub-result of this one can have a row with that many threads. JMeter counts them into a request and,
         * the same number, into its own sub-results; not into deeper ones, nor into any that a script adds later.
         */
        boolean mayCount(int rowThreads) {
            return rowThreads <= 0 || outer == null && rowThreads == threads && (names == null || firstThreads > 0);
        }

        /** By the time alone, for one that is not the first. */
        boolean hasRoomFor(long rowStart, long rowEnd, long outside) {
            // One that took no time may start at the request's very end, as the last embedded resource can
            return rowStart >= start - outside && (rowStart < realEnd || rowEnd <= realEnd + outside);
        }

        /** Whether the row, which starts with this sub-result and names no thread, can be the first of its own. */
        boolean opensWith(String row, long rowEnd) {
            String after = readOn || names != null && !opened ? null : nameBefore(row, 0);
            return after != null && (after.equals(label) || after.equals(besideNames)) && rowEnd <= realEnd + CLOCK_MILLIS;
        }

        void open(String row) {
            opened = true;
            names = nameBefore(row, 0);
            next = 1;
        }

        /** This group, as another thread than its request's goes on with it at the number given. */
        Request from(int number) {
            Request group = new Request(thread, label, threads, null, besideNames, start, realEnd, mayBeRenamed,
                    sampleStart, sampleEnd);
            group.names = names;
            group.next = number;
            return group;
        }

        /** Take the row {@link #holds} said is this request's: the request the thread's next row may belong to. */
        Request take(String row, long rowStart, long rowEnd, int rowThreads) {
            if (names == null) {
                firstThreads = rowThreads;
            }
            names = nameBefore(row, next);
            next++;
            return new Request(thread, row, rowThreads, this, names, rowStart, rowEnd, mayBeRenamed, sampleStart, sampleEnd);
        }

        /** "Login" of "Login-2" when {@code number} is 2, or null for a row not so numbered. */
        private static String nameBefore(String row, int number) {
            String end = "-" + number;
            return row != null && number != NO_SUB_RESULTS && row.endsWith(end) ? row.substring(0, row.length() - end.length()) : null;
        }
    }

    private static final class Pending {
        final String label;
        final long start;
        final long realEnd;
        final int children;
        /** Whether the row before it can be its last child, so that it generated no parent sample. */
        final boolean mayHaveHadItsChildren;

        Pending(String label, long start, long realEnd, int children, boolean mayHaveHadItsChildren) {
            this.label = label;
            this.start = start;
            this.realEnd = realEnd;
            this.children = children;
            this.mayHaveHadItsChildren = mayHaveHadItsChildren;
        }

        /**
         * Whether its thread's next row is its first child, by the time.
         *
         * @param otherwise what to take it for when the file does not say
         */
        boolean holds(long rowStart, long rowEnd, boolean otherwise) {
            if (rowStart >= start && rowStart < realEnd) {
                return true;
            }
            if (children == UNTIL_ITS_SPAN_ENDS) {
                return false;
            }
            if (mayHaveHadItsChildren) {
                return otherwise && rowStart == realEnd && rowEnd == realEnd;
            }
            // They are still to come. Its end is read from the clock after they ended, theirs from their own reading
            return rowStart >= start - CLOCK_MILLIS && rowEnd <= realEnd + CLOCK_MILLIS;
        }
    }

    private static final class Open {
        final String label;
        /** Children still to come, or {@link #UNTIL_ITS_SPAN_ENDS}. */
        int left;
        final long start;
        final long realEnd;

        Open(String label, int left, long start, long realEnd) {
            this.label = label;
            this.left = left;
            this.start = start;
            this.realEnd = realEnd;
        }
    }
}
