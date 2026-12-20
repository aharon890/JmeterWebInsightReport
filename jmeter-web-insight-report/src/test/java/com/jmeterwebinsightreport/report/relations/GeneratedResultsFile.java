package com.jmeterwebinsightreport.report.relations;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * A results file written the way JMeter writes one, from a seed, so a relation can be held over a thousand of them
 * and a failure names the file that broke it.
 *
 * <p>Three shapes, by the file's number: plain requests; rows that stand for several samples each (the
 * {@code SampleCount} and {@code ErrorCount} columns, B6); and Transaction Controllers that generate a parent sample,
 * whose row JMeter writes first and its children right after it on its thread ({@code CSVSaveService.saveSubResults}),
 * beside requests of the same names that ran on their own. Rows are in the order JMeter writes them: a result when it
 * ends, a transaction with its children when the transaction ends. A share of the response times sits exactly on a
 * bin edge of the histogram and the heatmap, or one millisecond either side.
 *
 * <p>The rows are the expected values' only source: nothing here asks WIR anything.
 */
final class GeneratedResultsFile {

    enum Shape { PLAIN, BATCHED, TRANSACTIONS }

    /** The histogram's and the heatmap's bin edges, ms ({@code SamplerBucketData.BIN_BOUNDARIES}, as the docs list them). */
    static final long[] BIN_EDGES = {50, 100, 200, 500, 1000, 2000, 5000};

    /** Response times on and beside every bin edge. */
    static final long[] EDGE_VALUES = {0, 1, 49, 50, 51, 99, 100, 101, 199, 200, 201, 499, 500, 501,
            999, 1000, 1001, 1999, 2000, 2001, 4999, 5000, 5001};

    /** The codes a failure gets; one message each, so an error group's message is the same whatever row came first. */
    private static final String[][] FAILURES = {
            {"500", "Internal Server Error"},
            {"404", "Not Found"},
            {"503", "Service Unavailable"},
            {"Non HTTP response code: java.net.SocketTimeoutException", "Non HTTP response message: Read timed out"},
    };

    /** The fewest rows a file holds, past its planned duration if need be: a split needs a result on each side. */
    static final int MIN_ROWS = 20;

    private static final String HEADER = "timeStamp,elapsed,label,responseCode,responseMessage,threadName,dataType,"
            + "success,failureMessage,bytes,sentBytes,grpThreads,allThreads,URL,Latency,IdleTime,Connect";

    /** One row of the file. */
    static final class Row {
        long start;
        long elapsed;
        String label;
        String code;
        String message;
        String thread;
        boolean success;
        long bytes;
        long sent;
        int threads;
        long latency;
        long connect;
        /** How many samples the row stands for (1 unless the file is batched), and how many of them failed. */
        int samples = 1;
        int errors;
        /** A Transaction Controller's own row. */
        boolean transaction;
        /** A row inside a transaction: one of the rows written right after its transaction's. */
        boolean child;

        /** When the row's samples ended, as the per-second figures key them (start + elapsed, T7). */
        long end() {
            return start + elapsed;
        }

        /** Each of the row's samples took this long (B6: the row's elapsed is their total, divided as a long). */
        long each() {
            return elapsed / samples;
        }

        Row copy() {
            Row r = new Row();
            r.start = start;
            r.elapsed = elapsed;
            r.label = label;
            r.code = code;
            r.message = message;
            r.thread = thread;
            r.success = success;
            r.bytes = bytes;
            r.sent = sent;
            r.threads = threads;
            r.latency = latency;
            r.connect = connect;
            r.samples = samples;
            r.errors = errors;
            r.transaction = transaction;
            r.child = child;
            return r;
        }
    }

    final int number;
    final long seed;
    final Shape shape;
    /** In the order the file holds them. */
    final List<Row> rows;

    private GeneratedResultsFile(int number, long seed, Shape shape, List<Row> rows) {
        this.number = number;
        this.seed = seed;
        this.shape = shape;
        this.rows = rows;
    }

    /** The file of this number, the same on every machine and every run. */
    static GeneratedResultsFile number(int number) {
        long seed = 0x5EEDL * 1_000_003L + number;
        Shape shape = Shape.values()[number % 3];
        return new GeneratedResultsFile(number, seed, shape, generate(new Random(seed), shape));
    }

    /** The same samples, rows in another order or another selection: a variant of this file. */
    GeneratedResultsFile with(List<Row> otherRows) {
        return new GeneratedResultsFile(number, seed, shape, otherRows);
    }

    @Override
    public String toString() {
        return "generated file " + number + " (" + shape + ", seed " + seed + ", " + rows.size() + " rows)";
    }

    // ---------------------------------------------------------------- the variants

    /**
     * The same rows in another order. Requests only: any order. With transactions, each thread's rows keep their order
     * (it is how the file says what nests, {@code TransactionRows}) and the threads are interleaved at random, as two
     * runs of one plan interleave them.
     */
    GeneratedResultsFile shuffled(Random random) {
        if (shape != Shape.TRANSACTIONS) {
            List<Row> out = new ArrayList<>(rows);
            Collections.shuffle(out, random);
            return with(out);
        }
        Map<String, List<Row>> byThread = byThread();
        List<String> threads = new ArrayList<>(byThread.keySet());
        int[] next = new int[threads.size()];
        int left = rows.size();
        List<Row> out = new ArrayList<>(rows.size());
        while (left > 0) {
            int t = random.nextInt(threads.size());
            List<Row> own = byThread.get(threads.get(t));
            if (next[t] < own.size()) {
                out.add(own.get(next[t]++));
                left--;
            }
        }
        return with(out);
    }

    /**
     * The rows split in two, file order kept in each half: each result to a half at random, a transaction with its
     * children as one result, so none loses a child and each half nests as the whole file did. Neither half is empty.
     */
    List<GeneratedResultsFile> split(Random random) {
        List<List<Row>> results = new ArrayList<>();
        for (Row r : rows) {
            if (r.child && !results.isEmpty()) {
                results.get(results.size() - 1).add(r);
            } else {
                List<Row> result = new ArrayList<>();
                result.add(r);
                results.add(result);
            }
        }
        boolean[] toA = new boolean[results.size()];
        int inA = 0;
        for (int i = 0; i < toA.length; i++) {
            toA[i] = random.nextBoolean();
            inA += toA[i] ? 1 : 0;
        }
        if (inA == 0) {
            toA[0] = true;
        } else if (inA == toA.length) {
            toA[toA.length - 1] = false;
        }
        List<Row> a = new ArrayList<>();
        List<Row> b = new ArrayList<>();
        for (int i = 0; i < toA.length; i++) {
            (toA[i] ? a : b).addAll(results.get(i));
        }
        List<GeneratedResultsFile> halves = new ArrayList<>(2);
        halves.add(with(a));
        halves.add(with(b));
        return halves;
    }

    private Map<String, List<Row>> byThread() {
        Map<String, List<Row>> byThread = new LinkedHashMap<>();
        for (Row r : rows) {
            byThread.computeIfAbsent(r.thread, k -> new ArrayList<>()).add(r);
        }
        return byThread;
    }

    // ---------------------------------------------------------------- the file

    /** The file's text: JMeter 5.6.3's default CSV columns, the two count columns added when the file is batched. */
    String csv() {
        StringBuilder out = new StringBuilder(rows.size() * 120);
        out.append(HEADER);
        if (shape == Shape.BATCHED) {
            out.append(",SampleCount,ErrorCount");
        }
        out.append('\n');
        for (Row r : rows) {
            out.append(r.start).append(',')
                    .append(r.elapsed).append(',')
                    .append(quoted(r.label)).append(',')
                    .append(quoted(r.code)).append(',')
                    .append(quoted(r.message)).append(',')
                    .append(quoted(r.thread)).append(',')
                    .append("text").append(',')
                    .append(r.success).append(',')
                    .append("").append(',')
                    .append(r.bytes).append(',')
                    .append(r.sent).append(',')
                    .append(r.threads).append(',')
                    .append(r.threads).append(',')
                    .append("null").append(',')
                    .append(r.latency).append(',')
                    .append(0).append(',')
                    .append(r.connect);
            if (shape == Shape.BATCHED) {
                out.append(',').append(r.samples).append(',').append(r.errors);
            }
            out.append('\n');
        }
        return out.toString();
    }

    private static String quoted(String field) {
        if (field.indexOf(',') < 0 && field.indexOf('"') < 0 && field.indexOf('\n') < 0) {
            return field;
        }
        return '"' + field.replace("\"", "\"\"") + '"';
    }

    // ---------------------------------------------------------------- generating

    /** What one thread writes at one moment: a result, or a transaction with its children (its row first). */
    private static final class Write {
        final long at;
        final String thread;
        final int seq;
        final List<Row> rows;

        Write(long at, String thread, int seq, List<Row> rows) {
            this.at = at;
            this.thread = thread;
            this.seq = seq;
            this.rows = rows;
        }
    }

    private static List<Row> generate(Random random, Shape shape) {
        int samplers = 1 + random.nextInt(6);
        int threadCount = 1 + random.nextInt(6);
        int targetRows = 20 + random.nextInt(381);
        long seconds = 1 + random.nextInt(180);
        // Not on a second: the run's first sample starts anywhere in its second
        long t0 = 1_700_000_000_000L + (long) random.nextInt(1_000_000_000) + random.nextInt(1000);
        long until = t0 + seconds * 1000;
        int transactions = shape == Shape.TRANSACTIONS ? 1 + random.nextInt(3) : 0;
        double edgeShare = 0.1 + 0.4 * random.nextDouble();
        double failShare = random.nextDouble() < 0.2 ? 0 : 0.25 * random.nextDouble();
        long ramp = Math.max(1, (until - t0) / (2L * threadCount));

        List<Write> writes = new ArrayList<>();
        int rowsSoFar = 0;
        int seq = 0;
        String[] threads = new String[threadCount];
        long[] clock = new long[threadCount];
        for (int t = 0; t < threadCount; t++) {
            threads[t] = "Thread Group 1-" + (t + 1);
            clock[t] = t0 + (t == 0 ? 0 : random.nextInt((int) Math.max(1, Math.min(Integer.MAX_VALUE, until - t0))));
        }
        // Thread 1 starts at t0 exactly, so every file's first sample starts where the run does
        while (rowsSoFar < targetRows) {
            int t = random.nextInt(threadCount);
            // A thread stops at the planned end, once the file holds its fewest rows
            if (clock[t] >= until && rowsSoFar >= MIN_ROWS) {
                boolean anyLeft = false;
                for (long c : clock) {
                    anyLeft |= c < until;
                }
                if (!anyLeft) {
                    break;
                }
                continue;
            }
            int active = (int) Math.min(threadCount, 1 + (clock[t] - t0) / ramp);
            List<Row> written = new ArrayList<>();
            if (transactions > 0 && random.nextDouble() < 0.4) {
                Row tx = new Row();
                tx.transaction = true;
                tx.label = "Transaction " + (1 + random.nextInt(transactions));
                tx.thread = threads[t];
                tx.start = clock[t];
                tx.threads = active;
                int children = 1 + random.nextInt(3);
                long at = tx.start;
                int failing = 0;
                String lastFailure = "200";
                List<Row> kids = new ArrayList<>(children);
                for (int c = 0; c < children; c++) {
                    // A step that only ever runs inside a transaction, or a request that also runs on its own
                    String name = random.nextBoolean() ? "Step " + (1 + random.nextInt(samplers))
                            : "Request " + (1 + random.nextInt(samplers));
                    Row child = request(random, shape, name, threads[t], at, active, edgeShare, failShare);
                    child.child = true;
                    kids.add(child);
                    at = child.end();
                    if (!child.success) {
                        failing++;
                        lastFailure = child.code;
                    }
                }
                // Its children nest only when the first one starts inside its span, start to end (TransactionRows):
                // children that all took 0 ms would be a span of nothing, and requests of their own
                tx.elapsed = Math.max(1, at - tx.start);
                tx.success = failing == 0;
                tx.code = lastFailure;
                tx.message = "Number of samples in transaction : " + children + ", number of failing samples : "
                        + failing;
                for (Row k : kids) {
                    tx.bytes += k.bytes;
                    tx.sent += k.sent;
                }
                written.add(tx);
                written.addAll(kids);
                clock[t] = tx.end() + random.nextInt(1500);
                writes.add(new Write(tx.end(), threads[t], seq++, written));
            } else {
                Row r = request(random, shape, "Request " + (1 + random.nextInt(samplers)), threads[t], clock[t],
                        active, edgeShare, failShare);
                written.add(r);
                clock[t] = r.end() + random.nextInt(1500);
                writes.add(new Write(r.end(), threads[t], seq++, written));
            }
            rowsSoFar += written.size();
        }
        writes.sort(Comparator.comparingLong((Write w) -> w.at).thenComparing(w -> w.thread)
                .thenComparingInt(w -> w.seq));
        List<Row> rows = new ArrayList<>(rowsSoFar);
        for (Write w : writes) {
            rows.addAll(w.rows);
        }
        return rows;
    }

    private static Row request(Random random, Shape shape, String label, String thread, long start, int active,
                               double edgeShare, double failShare) {
        Row r = new Row();
        r.label = label;
        r.thread = thread;
        r.start = start;
        r.threads = active;
        r.samples = shape == Shape.BATCHED ? 1 + random.nextInt(5) : 1;
        long each = responseTime(random, edgeShare);
        // A batched row on an edge stands for samples that each took the edge; otherwise its total is any number,
        // and each sample takes the total divided as a long (B6)
        r.elapsed = r.samples == 1 || random.nextBoolean() ? each * r.samples : each * r.samples + random.nextInt(r.samples);
        if (shape == Shape.BATCHED) {
            r.errors = random.nextDouble() < failShare * 2 ? 1 + random.nextInt(r.samples) : 0;
            r.success = r.errors == 0;
        } else {
            r.success = random.nextDouble() >= failShare;
            r.errors = r.success ? 0 : 1;
        }
        if (r.success) {
            r.code = "200";
            r.message = "OK";
        } else {
            String[] f = FAILURES[random.nextInt(FAILURES.length)];
            r.code = f[0];
            r.message = f[1];
        }
        r.bytes = 100 + random.nextInt(50_000);
        r.sent = 50 + random.nextInt(2_000);
        r.latency = (long) (r.elapsed * (0.3 + 0.7 * random.nextDouble()));
        r.connect = random.nextBoolean() ? 0 : (long) (r.latency * random.nextDouble());
        return r;
    }

    private static long responseTime(Random random, double edgeShare) {
        double u = random.nextDouble();
        if (u < edgeShare) {
            return EDGE_VALUES[random.nextInt(EDGE_VALUES.length)];
        }
        if (u < edgeShare + (1 - edgeShare) * 0.75) {
            // a long-tailed bulk around a few hundred ms
            return Math.min(30_000, Math.round(Math.exp(3 + 3.5 * random.nextDouble())));
        }
        return random.nextInt(8_000);
    }
}
