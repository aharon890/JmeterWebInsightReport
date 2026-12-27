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
 * <p>When that last row took 0 ms, the file does not say whether it ran inside, and the outer row is nested in the
 * inner by the time alone. Such a nesting is in doubt, and so is every one that starts in it ({@code Open.inDoubt}): it
 * takes no row that starts after its end, and it is over at the first transaction whose children certainly came before
 * it. So one that is wrong costs the rows up to its end, a sampler that starts right there among them, and not all that
 * follow: a pause counts among the N and writes no row, so the N alone would go on taking them.
 *
 * <p>A transaction without a parent sample inside one with it reached every listener by itself, before, and its row
 * comes first. JMeter writes no thread's name into the row of the one right inside the parent sample, and the parent
 * sample's row comes next. So a row without a thread, between two transactions of a thread and around the first, says
 * that the second is a parent sample and that the first is not ({@link #isAParentSampleAround}). When both took the
 * same time, they may as well be parent samples, one inside the other, and the row between them another thread's: then
 * the time alone decides, as everywhere.
 *
 * <p>A transaction whose steps took 0 ms together, after a pause or not, has its first child at its very
 * end, where the thread's next sampler may start too. Such a row is a child only when two things are certain:
 * <ul>
 *   <li>the file was saved with the transactions' children ({@code jmeter.save.saveservice.subresults}): a first
 *       reading of the whole file shows it ({@link #showsChildren()}). Without them the next row is the plan's next
 *       sampler;</li>
 *   <li>none of its children can have come before it: the row before began earlier than the transaction. When that
 *       one began in the same millisecond, it may be the child, and nothing in the file says so.</li>
 * </ul>
 * Everywhere else such a row stays a sample of its own: a row too many, and never a sample lost. A transaction opened
 * this way takes no row outside its own time, by more than the clock's millisecond, and no failed one beyond the
 * failing samples it counted. In a file with a parent sample around such transactions it takes no transaction either
 * that may lie around it.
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
    private static final String FAILING = "number of failing samples : ";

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
    /** The transaction rows that name no thread, the last one first: each ran right inside a parent sample. */
    private final Deque<TransactionRow> withoutAThread = new ArrayDeque<>();
    private long rowsRead;
    private int rowsRemembered;
    /** Whether a thread may have been forgotten: one without a row before is then not known to be new. */
    private boolean forgot;
    static final int ROWS_REMEMBERED = 50_000;
    /** What JMeter names the threads that download a page's resources ({@code ResourcesDownloader}). */
    private static final String DOWNLOAD_THREAD = "ResDownload-";
    /** How far outside its request a sub-result may lie, when the two were timed by two readings of the clock. */
    private static final long CLOCK_MILLIS = 1;
    /** Whether the file is known to hold the transactions' children, from a first reading. */
    private final boolean childrenAreSaved;
    /** Whether a first reading met a parent sample around transactions without one ({@link #isAParentSampleAround}). */
    private final boolean parentSamplesLieAroundOthers;
    private boolean aParentSampleIsAroundOthers;
    /** What this reading shows of the transactions' children: {@link #showsChildren()}. */
    private long transactionsWithAChild;
    private long transactionsThatLookEmpty;
    private boolean aTransactionIsEmpty;
    /** The names a transaction row carries anywhere in the file: an unmarked row of one was cut off. */
    private final Set<String> parentSampleTransactions = new HashSet<>();

    /** Reading a file with no knowledge of its transaction names beyond the rows already read. */
    TransactionRows() {
        this(java.util.Collections.emptySet(), false);
    }

    /**
     * @param transactionNames every label a transaction row carries anywhere in the file
     * @param childrenAreSaved whether a first reading of the file {@link #showsChildren showed} that it holds them
     */
    TransactionRows(Set<String> transactionNames, boolean childrenAreSaved) {
        this(transactionNames, childrenAreSaved, false);
    }

    private TransactionRows(Set<String> transactionNames, boolean childrenAreSaved, boolean parentSamplesLieAroundOthers) {
        parentSampleTransactions.addAll(transactionNames);
        this.childrenAreSaved = childrenAreSaved;
        this.parentSamplesLieAroundOthers = parentSamplesLieAroundOthers;
    }

    /** For the reading that counts, once this one has read every row: it knows what this one showed of the whole file. */
    TransactionRows forTheSecondReading() {
        return new TransactionRows(parentSampleTransactions, showsChildren(), aParentSampleIsAroundOthers);
    }

    /**
     * Whether the rows read so far show that the file was saved with the transactions' children: most transactions that
     * took time have one that began well inside them, and none is certainly empty. Without the children the thread's
     * next row begins where the transaction ended, and a clock set back in between makes only a few look otherwise.
     */
    boolean showsChildren() {
        return !aTransactionIsEmpty && transactionsWithAChild > transactionsThatLookEmpty;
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
     * @param failed  whether the sample failed
     * @return whose child the row is — a parent-sample transaction's, or a request's — or null
     */
    @SuppressWarnings("checkstyle:ParameterNumber")
    Nesting parentOf(String thread, String label, String message, long start, long elapsed, long idle, int threads,
                     boolean failed) {
        long realEnd = start + Math.max(0, elapsed) + Math.max(0, idle);
        rowsRead++;
        boolean transactionRow = message != null && message.startsWith(MARKER);
        TransactionRow asATransaction = transactionRow ? new TransactionRow(start, realEnd, rowsRead) : null;
        if (thread == null || thread.isEmpty()) {
            if (transactionRow) {
                withoutAThread.addFirst(asATransaction);
                if (withoutAThread.size() > GROUPS_REMEMBERED) {
                    withoutAThread.removeLast();
                }
            }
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
        while (!stack.isEmpty() && stack.peekLast().isOverBefore(start, realEnd, failed)) {
            stack.removeLast();
        }
        // Among a parent sample's children, a transaction row is one that generated a parent sample too: the others
        // reached every listener by themselves, before
        boolean inAParentSample = isInAParentSample(stack);
        boolean childrenCameFirst = transactionRow && !inAParentSample && last != null && last.ranInside(start, realEnd);
        Pending transaction = pending.remove(thread);
        boolean aParentSample = transactionRow && isAParentSampleAround(transaction, last, asATransaction);
        if (aParentSample) {
            stack.clear();
            transaction = null;
            childrenCameFirst = false;
        }
        if (transaction != null && !childrenCameFirst) {
            if (transaction.surelyHolds(start, realEnd, transactionRow)) {
                transactionsWithAChild++;
            } else if (transaction.looksEmpty(start, realEnd)) {
                transactionsThatLookEmpty++;
                aTransactionIsEmpty |= !transaction.hasRoomFor(start, realEnd);
            }
        }
        boolean holdsIt = transaction != null && !childrenCameFirst && transaction.holds(start);
        if (holdsIt || transaction != null && !childrenCameFirst && childrenAreSaved
                && transaction.holdsAtItsEnd(start, realEnd, failed)
                && !(transactionRow && parentSamplesLieAroundOthers && start <= transaction.start
                        && realEnd >= transaction.realEnd)) {
            boolean inDoubt = transaction.inDoubt && !transaction.surelyHolds(start, realEnd, transactionRow);
            stack.addLast(new Open(transaction, !holdsIt, inDoubt));
            inAParentSample = isInAParentSample(stack);
            if (transaction.children != UNTIL_ITS_SPAN_ENDS) {
                parentSampleTransactions.add(transaction.label);
            }
        } else if (transaction != null && transaction.children != UNTIL_ITS_SPAN_ENDS) {
            // It generated no parent sample, and may be the last child of this one, which then generated none either
            last = Request.transaction(thread, transaction.label, transaction.row);
            childrenCameFirst = transactionRow && !inAParentSample && last.ranInside(start, realEnd);
        }
        if (childrenCameFirst) {
            stack.clear();
        }

        String parent = null;
        Open outermost = stack.peekFirst();
        if (outermost != null) {
            Open innermost = stack.peekLast();
            parent = innermost.label;
            innermost.failuresLeft -= failed ? 1 : 0;
            if (innermost.left != UNTIL_ITS_SPAN_ENDS && --innermost.left == 0) {
                stack.removeLast();
            }
        }

        int children = childrenIn(message);
        if (childrenCameFirst) {
            requests.put(thread, Request.transaction(thread, label, asATransaction));
        } else if (children > 0) {
            boolean inDoubt = !aParentSample
                    && (parent != null ? !inAParentSample : last != null ? last.sampleStart >= start : forgot);
            boolean mayHaveHadThem = inDoubt
                    || !aParentSample && parent == null && last != null && last.mayBeAChildFrom(start);
            pending.put(thread, new Pending(label, start, realEnd, elapsed, children, failuresIn(message), mayHaveHadThem,
                    inDoubt, asATransaction));
        } else {
            // Cut off at the test end, or a request named like a transaction: only a transaction's
            // children start inside its span, so the next row of the thread tells them apart
            boolean mayBeATransaction = parentSampleTransactions.contains(label);
            if (mayBeATransaction) {
                pending.put(thread, new Pending(label, start, realEnd, elapsed, UNTIL_ITS_SPAN_ENDS, 0, true, false,
                        null));
            }
            requests.put(thread, new Request(thread, label, threads, null, null, start, realEnd, !mayBeATransaction,
                    inAParentSample ? outermost.start : start, inAParentSample ? outermost.realEnd : realEnd));
        }
        if (stack.isEmpty()) {
            open.remove(thread);
        }
        return parent == null ? null : new Nesting(parent, true, thread);
    }

    /**
     * Whether a transaction row generated a parent sample around the thread's row before it, a transaction that
     * generated none: by a row in between that names no thread, as the class says.
     *
     * @param transaction the row before, when it may still have children to come
     * @param last        the row before, when it had them
     */
    private boolean isAParentSampleAround(Pending transaction, Request last, TransactionRow row) {
        TransactionRow inner = transaction != null ? transaction.row : last != null ? last.transactionRow : null;
        if (inner == null) {
            return false;
        }
        for (TransactionRow between : withoutAThread) {
            if (between.place < inner.place) {
                return false;
            }
            if (inner.liesIn(between) && between.liesIn(row)) {
                aParentSampleIsAroundOthers = true;
                return transaction == null || !transaction.holds(row.start) || row.realEnd > transaction.realEnd;
            }
        }
        return false;
    }

    /** Whether the open transactions certainly generated a parent sample: only a file that holds the children can say so. */
    private boolean isInAParentSample(Deque<Open> stack) {
        return childrenAreSaved && !stack.isEmpty() && !stack.peekFirst().inDoubt;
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
        return message == null || !message.startsWith(MARKER) ? 0 : numberAt(message, MARKER.length());
    }

    /** The M of "Number of samples in transaction : N, number of failing samples : M". */
    private static int failuresIn(String message) {
        int at = message.indexOf(FAILING);
        return at < 0 ? 0 : numberAt(message, at + FAILING.length());
    }

    /** The number that begins there, or 0. */
    private static int numberAt(String message, int from) {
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
        /** Its row when it is a transaction, or null. */
        TransactionRow transactionRow;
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
        static Request transaction(String thread, String label, TransactionRow row) {
            Request last = new Request(thread, label, 0, null, null, row.start, row.realEnd, false, row.start, row.realEnd);
            last.next = NO_SUB_RESULTS;
            last.transactionRow = row;
            return last;
        }

        /**
         * Whether its sample's time lies inside the one given, and took some: one that took none lies in both its
         * neighbours. The clock may have moved by a millisecond in between, and a sample before this time ends at its
         * start, give or take that one.
         */
        boolean ranInside(long from, long to) {
            return sampleStart >= from && sampleEnd > from && sampleEnd <= to
                    || sampleStart >= from - CLOCK_MILLIS && sampleEnd > from + CLOCK_MILLIS
                    && sampleEnd <= to + CLOCK_MILLIS;
        }

        /** Whether a transaction that starts then may have had it as a child. */
        boolean mayBeAChildFrom(long from) {
            return sampleStart >= from - CLOCK_MILLIS;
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

    /** A transaction's time, and its row's place in the file. */
    private static final class TransactionRow {
        final long start;
        final long realEnd;
        final long place;

        TransactionRow(long start, long realEnd, long place) {
            this.start = start;
            this.realEnd = realEnd;
            this.place = place;
        }

        boolean liesIn(TransactionRow outer) {
            return start >= outer.start - CLOCK_MILLIS && realEnd <= outer.realEnd + CLOCK_MILLIS;
        }
    }

    private static final class Pending {
        final String label;
        final long start;
        final long realEnd;
        final long elapsed;
        final int children;
        final int failures;
        /** Whether the row before it can be its last child, so that it generated no parent sample. */
        final boolean mayHaveHadItsChildren;
        /** The same without the clock's millisecond, or because it starts in a nesting that is in doubt itself. */
        final boolean inDoubt;
        /** Its row, or null for a row that does not say it is a transaction's. */
        final TransactionRow row;

        @SuppressWarnings("checkstyle:ParameterNumber")
        Pending(String label, long start, long realEnd, long elapsed, int children, int failures,
                boolean mayHaveHadItsChildren, boolean inDoubt, TransactionRow row) {
            this.label = label;
            this.start = start;
            this.realEnd = realEnd;
            this.elapsed = elapsed;
            this.children = children;
            this.failures = failures;
            this.mayHaveHadItsChildren = mayHaveHadItsChildren;
            this.inDoubt = inDoubt;
            this.row = row;
        }

        /** Whether its thread's next row, which starts then, is its first child, by the time alone. */
        boolean holds(long rowStart) {
            return rowStart >= start && rowStart < realEnd;
        }

        /**
         * Whether a row that starts where the thread's next sampler may start too is its first child, in a file that
         * holds the children: when they are still to come. Its end is read from the clock after they ended, theirs from
         * their own reading.
         */
        boolean holdsAtItsEnd(long rowStart, long rowEnd, boolean failed) {
            return children != UNTIL_ITS_SPAN_ENDS && !mayHaveHadItsChildren && hasRoomFor(rowStart, rowEnd)
                    && (!failed || failures > 0);
        }

        boolean hasRoomFor(long rowStart, long rowEnd) {
            return rowStart >= start - CLOCK_MILLIS && rowEnd <= realEnd + CLOCK_MILLIS;
        }

        /** Whether the row certainly ran inside it: by more than the clock's millisecond, and it is not one around it. */
        boolean surelyHolds(long rowStart, long rowEnd, boolean transactionRow) {
            return children != UNTIL_ITS_SPAN_ENDS && rowStart >= start
                    && (transactionRow ? rowEnd : rowStart) < realEnd - CLOCK_MILLIS;
        }

        /**
         * Whether the row, which starts then, says that its children are not in the file: none came before it, and the
         * row is where the thread's next sampler starts. One that took no time says nothing, unless the row can be no
         * child of it; one that took time may have spent it on a timer, and its children none.
         */
        boolean looksEmpty(long rowStart, long rowEnd) {
            return children != UNTIL_ITS_SPAN_ENDS && !mayHaveHadItsChildren && rowStart >= realEnd - CLOCK_MILLIS
                    && (elapsed > CLOCK_MILLIS || !hasRoomFor(rowStart, rowEnd));
        }
    }

    private static final class Open {
        final String label;
        final long start;
        final long realEnd;
        private final Pending transaction;
        /** Whether it was opened by a row at its end ({@link Pending#holdsAtItsEnd}), and holds no other. */
        private final boolean tookNoTime;
        /** Whether it may have generated no parent sample: the row before it may be its last child, the one after around it. */
        final boolean inDoubt;
        /** Children still to come, or {@link #UNTIL_ITS_SPAN_ENDS}; and how many of them may have failed. */
        int left;
        int failuresLeft;

        Open(Pending transaction, boolean tookNoTime, boolean inDoubt) {
            this.label = transaction.label;
            this.start = transaction.start;
            this.realEnd = transaction.realEnd;
            this.transaction = transaction;
            this.tookNoTime = tookNoTime;
            this.inDoubt = inDoubt;
            this.left = transaction.children;
            this.failuresLeft = transaction.failures;
        }

        /** Whether the row, the next of its thread, is certainly none of its children, however many are to come. */
        boolean isOverBefore(long rowStart, long rowEnd, boolean failed) {
            return left == UNTIL_ITS_SPAN_ENDS && rowStart >= realEnd
                    || inDoubt && rowStart > realEnd + CLOCK_MILLIS
                    || tookNoTime && (!transaction.hasRoomFor(rowStart, rowEnd) || failed && failuresLeft <= 0);
        }
    }
}
