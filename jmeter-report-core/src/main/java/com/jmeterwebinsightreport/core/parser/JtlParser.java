package com.jmeterwebinsightreport.core.parser;

import com.jmeterwebinsightreport.core.model.ApdexThresholds;
import com.jmeterwebinsightreport.core.model.ReportData;
import com.jmeterwebinsightreport.core.rundata.RunSample;
import com.jmeterwebinsightreport.core.rundata.SampleFeed;
import com.jmeterwebinsightreport.core.stats.LiveStatisticsEngine;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

/**
 * Parses JMeter JTL/CSV result files and produces ReportData via LiveStatisticsEngine.
 *
 * <p>Reads RFC 4180 CSV: fields may be quoted, quoted fields may contain commas and
 * newlines, and a doubled quote inside a quoted field is a literal quote. JMeter writes
 * exactly this format for {@code responseMessage} and assertion text, both of which
 * routinely contain newlines.
 *
 * <p>All parsing state is local to {@link #parse}, so an instance is reusable and safe
 * to call from more than one thread.
 */
public class JtlParser {

    private static final Logger log = LoggerFactory.getLogger(JtlParser.class);

    /** UTF-8 byte-order mark. JMeter's GUI writes one; it must not become part of the first
     *  header, or validateHeaders rejects the file with a misleading "Missing required JTL
     *  column: timeStamp". Written as a code point so the source encoding cannot alter it. */
    private static final char BOM = (char) 0xFEFF;

    /** Safety valve: an unbalanced quote in a malformed file must not swallow the whole file. */
    private static final int MAX_LINES_PER_RECORD = 1000;

    /** How many skipped rows to name individually before summarising. */
    private static final int MAX_REPORTED_ERRORS = 3;

    /** How many records before the first transaction or sub-result the first reading goes back to. */
    private static final int RECORDS_BEFORE = 1_000;

    private long rampUpDurationMillis;
    private ApdexThresholds apdexThresholds = ApdexThresholds.DEFAULT;
    /** {@code sampleresult.timestamp.start}: whether the file's timeStamp is when a sample started
     *  (JMeter's shipped setting) or when it ended. JMeter itself reads the file with this setting
     *  ({@code SampleResult.stampAndTime}: start = timeStamp - elapsed when false); reading every
     *  timeStamp as a start shifted each sample by its own elapsed time and stretched the run's
     *  window (S46: 3 m 10 s against 3 m 4 s, B3). */
    private boolean timestampIsStart = true;
    /** {@code jmeter.save.saveservice.assertion_results_failure_message}: whether a failed assertion's
     *  message is a 2xx failure's type of error, as JMeter's HTML report reads it ({@code
     *  ErrorsSummaryConsumer}); off, every such failure is "Assertion failed" (E1). */
    private boolean failureMessageTypesErrors = true;
    /** Sees every sample fed, with an id and its parent's id: the -g path's run data (spec 001). */
    private Consumer<RunSample> sampleTap;
    private IntConsumer transactionsNotKnownTap = count -> { };

    public void setRampUpDurationMillis(long rampUpDurationMillis) {
        this.rampUpDurationMillis = rampUpDurationMillis;
    }

    public void setApdexThresholds(ApdexThresholds apdexThresholds) {
        this.apdexThresholds = apdexThresholds;
    }

    public void setFailureMessageTypesErrors(boolean failureMessageTypesErrors) {
        this.failureMessageTypesErrors = failureMessageTypesErrors;
    }

    /**
     * Hands every sample the parse feeds to {@code tap} as well, each with an id and its parent's id, so it can be
     * written as run data that rebuilds the same report (spec 001, {@code webinsight.report.rundata}).
     */
    public void setSampleTap(Consumer<RunSample> tap) {
        this.sampleTap = tap;
    }

    /**
     * Hands {@link com.jmeterwebinsightreport.core.model.TestMetadata#getTransactionsNotKnown} to {@code tap} before the
     * first sample is handed on: run data has it in its first line.
     */
    public void setTransactionsNotKnownTap(IntConsumer tap) {
        this.transactionsNotKnownTap = tap;
    }

    public void setTimestampIsStart(boolean timestampIsStart) {
        this.timestampIsStart = timestampIsStart;
    }

    /**
     * Parse a JTL file and return ReportData.
     *
     * @param jtlFile the JTL/CSV result file
     * @param testName name for the report
     * @return parsed and aggregated report data
     * @throws IOException if the file cannot be read, is not a CSV JTL, or contains no
     *         sample that could be parsed
     */
    public ReportData parse(File jtlFile, String testName) throws IOException {
        return parse(jtlFile, testName, new LiveStatisticsEngine());
    }

    /** {@link #parse(File, String)} into a given engine — the seam a test hands a failing one. */
    ReportData parse(File jtlFile, String testName, LiveStatisticsEngine engine) throws IOException {
        engine.setRampUpDurationMillis(rampUpDurationMillis);
        engine.setApdexThresholds(apdexThresholds);

        long recordsParsed = 0;
        long recordsSkipped = 0;
        int transactionsNotKnown;
        List<String> firstErrors = new ArrayList<>(MAX_REPORTED_ERRORS);

        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(new FileInputStream(jtlFile), StandardCharsets.UTF_8))) {

            String headerLine = readRecord(reader);
            if (headerLine == null) {
                throw new IOException("Empty JTL file: " + jtlFile);
            }
            headerLine = stripBom(headerLine);
            rejectXmlJtl(headerLine, jtlFile);

            Map<String, Integer> headers = parseHeaders(headerLine);
            validateHeaders(headers);

            int colTimestamp = headers.get("timeStamp");
            int colElapsed = headers.get("elapsed");
            int colLabel = headers.get("label");
            int colCode = headers.get("responseCode");
            int colMessage = headers.getOrDefault("responseMessage", -1);
            int colThread = headers.getOrDefault("threadName", -1);
            int colSuccess = headers.get("success");
            int colBytes = headers.getOrDefault("bytes", -1);
            int colSentBytes = headers.getOrDefault("sentBytes", -1);
            // Prefer total concurrent threads (allThreads) over per-group (grpThreads).
            int colAllThreads = headers.getOrDefault("allThreads", -1);
            int colGrpThreads = headers.getOrDefault("grpThreads", -1);
            int colThreads = colAllThreads >= 0 ? colAllThreads : colGrpThreads;
            // The computer the engine ran on (jmeter.save.saveservice.hostname=true)
            int colHostname = headers.getOrDefault("Hostname", -1);
            int colConnect = headers.getOrDefault("Connect", -1);
            int colLatency = headers.getOrDefault("Latency", -1);
            int colUrl = headers.getOrDefault("URL", -1);
            // Written with jmeter.save.saveservice.sample_count=true (SampleCount above 1 for a row
            // JMeter aggregated, distributed Statistical mode), always together. See ParsedSample.feed.
            int colSampleCount = headers.getOrDefault("SampleCount", -1);
            int colErrorCount = headers.getOrDefault("ErrorCount", -1);
            // A transaction's real end, to tell a controller that generated a parent sample from one
            // that did not (TransactionRows)
            int colIdle = headers.getOrDefault("IdleTime", -1);
            // The first failed assertion's message: a 2xx failure's type of error (E1)
            int colFailure = failureMessageTypesErrors ? headers.getOrDefault("failureMessage", -1) : -1;
            // Which transactions of the file generated a parent sample, before any row is read (TransactionKinds)
            TransactionKinds kinds = kindsOfTransactions(jtlFile, headers, timestampIsStart);
            transactionsNotKnown = kinds.notKnown();
            transactionsNotKnownTap.accept(transactionsNotKnown);
            Rows transactions = new Rows(kinds, colIdle >= 0 || !timestampIsStart, sampleTap, colAllThreads < 0);

            int expectedColumns = headers.size();
            List<String> physicalLines;
            long recordNum = 1;
            while ((physicalLines = readRecordLines(reader)) != null) {
                String record = String.join("\n", physicalLines);
                long firstLineNum = recordNum + 1;
                recordNum += physicalLines.size();
                if (record.trim().isEmpty()) continue;

                if (consume(engine, record, (int) firstLineNum, timestampIsStart, expectedColumns, colTimestamp, colElapsed,
                        colLabel, colCode, colSuccess, colBytes, colSentBytes, colConnect, colLatency,
                        colThreads, colMessage, colThread, colUrl, colSampleCount, colErrorCount, colIdle,
                        colFailure, colHostname, transactions)) {
                    recordsParsed++;
                    continue;
                }

                // The record failed to parse. If it was stitched together from several
                // physical lines, the join was almost certainly caused by a stray unbalanced
                // quote rather than a genuine multi-line field — and blindly discarding it
                // would throw away every valid row that got swallowed with it (up to the
                // join cap). Fall back to parsing each physical line on its own.
                int recovered = 0;
                int lost = 0;
                if (physicalLines.size() > 1) {
                    int line = (int) firstLineNum - 1;
                    for (String physical : physicalLines) {
                        line++;
                        if (physical.trim().isEmpty()) continue;
                        if (consume(engine, physical, line, timestampIsStart, expectedColumns,
                                colTimestamp, colElapsed, colLabel, colCode, colSuccess, colBytes,
                                colSentBytes, colConnect, colLatency, colThreads, colMessage,
                                colThread, colUrl, colSampleCount, colErrorCount, colIdle, colFailure,
                                colHostname, transactions)) {
                            recovered++;
                        } else {
                            lost++;
                        }
                    }
                    recordsParsed += recovered;
                    recordsSkipped += lost;
                    if (firstErrors.size() < MAX_REPORTED_ERRORS) {
                        firstErrors.add("rows " + firstLineNum + "-" + recordNum
                                + ": unbalanced quote joined " + physicalLines.size()
                                + " lines; recovered " + recovered + ", skipped " + lost);
                    }
                    log.warn("Unbalanced quote in {} joined rows {}-{}; recovered {} of them individually",
                            jtlFile.getName(), firstLineNum, recordNum, recovered);
                } else {
                    recordsSkipped++;
                    if (firstErrors.size() < MAX_REPORTED_ERRORS) {
                        firstErrors.add("row " + recordNum + ": unparseable");
                    }
                }
            }
        }

        reportSkippedRecords(jtlFile, recordsParsed, recordsSkipped, firstErrors);

        log.info("Parsed {} samples from JTL file: {}", recordsParsed, jtlFile.getName());
        ReportData data = engine.buildReportData(testName);
        if (transactionsNotKnown > 0) {
            log.warn("{} does not show for {} of its transactions and requests whether the samples after them ran inside them",
                    jtlFile.getName(), transactionsNotKnown);
            data.getMetadata().setTransactionsNotKnown(transactionsNotKnown);
        }
        return data;
    }

    /**
     * Parse one record and feed it to the engine.
     *
     * <p>Only the parse is caught. It used to be one try around parsing AND feeding, so an engine
     * that threw part-way through a record — after {@code recordSample}, in {@code recordError} —
     * was read as "could not parse": the sample stayed in the statistics, the row was counted as
     * skipped, and a record joined from several physical lines was handed back line by line, so
     * the engine recorded the same sample again (CORE-3). A failure inside the engine is a defect,
     * not a malformed row, and it propagates.
     *
     * @return true if the record yielded a sample, false if it could not be parsed
     * @throws IllegalStateException when the engine fails on a record that parsed
     */
    @SuppressWarnings("checkstyle:ParameterNumber")
    private static boolean consume(LiveStatisticsEngine engine, String record, int line, boolean timestampIsStart,
                                   int expectedColumns, int colTimestamp, int colElapsed, int colLabel, int colCode,
                                   int colSuccess, int colBytes, int colSentBytes, int colConnect,
                                   int colLatency, int colThreads, int colMessage, int colThread,
                                   int colUrl, int colSampleCount, int colErrorCount, int colIdle,
                                   int colFailure, int colHostname, Rows transactions) {
        ParsedSample sample;
        try {
            sample = parseSample(record, expectedColumns, colTimestamp, colElapsed, colLabel,
                    colCode, colSuccess, colBytes, colSentBytes, colConnect, colLatency, colThreads,
                    colMessage, colThread, colUrl, colSampleCount, colErrorCount, colIdle, colFailure,
                    colHostname);
        } catch (RuntimeException e) {
            return false;
        }
        if (sample == null) {
            return false;
        }
        if (!timestampIsStart) {
            // The row was stamped at its end; the engine places and windows samples by start. An
            // end-stamped transaction row's stamp is its real end, after its pauses (IdleTime), so its
            // start is stamp - elapsed - idle, where the listener starts it (getStartTime()): starting
            // it at stamp - elapsed gave a rebuild that began with one another start, duration and
            // runId than the run report (review, 2026-11-05). Its end stays the stamp.
            sample.end = sample.timestamp;
            sample.timestamp -= sample.elapsed + Math.max(0, sample.idle);
        } else {
            // A start-stamped row ends where its SampleResult ends it, start + elapsed + idle: a transaction
            // with "include timers" off ends after its pauses (B7), as the run report and the Aggregate
            // Report in the plan measure it. Ending it at start + elapsed measured E31's rebuilt "Whole
            // session" over 694 ms where both measure 698 (R07's table check, 2026-11-06).
            sample.end = sample.timestamp + Math.max(0, sample.elapsed) + Math.max(0, sample.idle);
        }
        long realStart = sample.timestamp;
        TransactionRows.Nesting parent = transactions.nesting.parentOf(sample.thread, sample.label, sample.message,
                realStart, sample.elapsed, sample.idle, colThreads >= 0 ? sample.threads : -1,
                transactions.kinds.of(line));
        try {
            // A row is the whole run's when a listener in the plan received it itself: nested in
            // nothing, as JMeter's Aggregate Report in the plan counts it
            sample.feed(engine, parent, transactions);
        } catch (RuntimeException e) {
            throw new IllegalStateException("The statistics engine failed on the sample '"
                    + sample.label + "' at " + sample.timestamp + ", a row that parsed: "
                    + describe(e), e);
        }
        return true;
    }

    /**
     * One record's fields, read and nothing more — or null when the record is not a record.
     * Never touches the engine, so whatever it throws is a parse failure.
     */
    @SuppressWarnings("checkstyle:ParameterNumber")
    private static ParsedSample parseSample(String record, int expectedColumns,
                                            int colTimestamp, int colElapsed, int colLabel,
                                            int colCode, int colSuccess, int colBytes,
                                            int colSentBytes, int colConnect, int colLatency,
                                            int colThreads, int colMessage, int colThread,
                                            int colUrl, int colSampleCount, int colErrorCount,
                                            int colIdle, int colFailure, int colHostname) {
        String[] fields = parseCsvLine(record);
        // A field count nowhere near the header's means this is not a record —
        // most often the tail of a wrongly-joined line. Reject it so the caller
        // can try the physical lines individually.
        if (fields.length < expectedColumns) {
            return null;
        }

        ParsedSample s = new ParsedSample();
        s.timestamp = Long.parseLong(fields[colTimestamp].trim());
        s.elapsed = Long.parseLong(fields[colElapsed].trim());
        s.label = fields[colLabel];
        s.responseCode = fields[colCode];
        s.success = Boolean.parseBoolean(fields[colSuccess].trim());
        s.bytes = colBytes >= 0 && colBytes < fields.length
                ? parseLongSafe(fields[colBytes]) : 0;
        s.sentBytes = colSentBytes >= 0 && colSentBytes < fields.length
                ? parseLongSafe(fields[colSentBytes]) : 0;
        s.connectTime = colConnect >= 0 && colConnect < fields.length
                ? parseLongSafe(fields[colConnect]) : -1;
        s.latency = colLatency >= 0 && colLatency < fields.length
                ? parseLongSafe(fields[colLatency]) : -1;
        s.threads = colThreads >= 0 && colThreads < fields.length
                ? parseIntSafe(fields[colThreads]) : 0;
        s.hostname = colHostname >= 0 && !fields[colHostname].isEmpty() ? fields[colHostname] : null;
        // Every row's, not only a failure's: a transaction row is known by its message, and its
        // children by their thread (TransactionRows)
        s.message = colMessage >= 0 && colMessage < fields.length ? fields[colMessage] : "";
        s.thread = colThread >= 0 && colThread < fields.length ? fields[colThread] : "";
        s.idle = colIdle >= 0 && colIdle < fields.length ? parseLongSafe(fields[colIdle]) : 0;
        if (!s.success) {
            s.url = colUrl >= 0 && colUrl < fields.length ? fields[colUrl] : null;
            s.failureMessage = colFailure >= 0 && colFailure < fields.length ? fields[colFailure] : null;
        }
        if (colSampleCount >= 0 && colSampleCount < fields.length) {
            s.samples = Math.max(1, parseLongSafe(fields[colSampleCount]));
        }
        if (colErrorCount >= 0 && colErrorCount < fields.length) {
            s.errors = parseLongSafe(fields[colErrorCount]);
        }
        return s;
    }

    /**
     * The nesting of the rows, and, when a tap is set, their ids: a row's parent is the latest row of the parent's
     * thread with the parent's name, which JMeter writes before its children (TransactionRows).
     */
    private static final class Rows {
        final TransactionKinds kinds;
        final TransactionRows nesting;
        final Consumer<RunSample> tap;
        /** The file has no allThreads: a row's threads are its thread group's. */
        final boolean threadsOfItsGroup;
        private final Map<String, Map<String, String>> latestByThread = new java.util.HashMap<>();
        private long next;

        Rows(TransactionKinds kinds, boolean endsKnown, Consumer<RunSample> tap, boolean threadsOfItsGroup) {
            this.kinds = kinds;
            this.nesting = new TransactionRows(kinds.names(), endsKnown, kinds.firstSubResults());
            this.tap = tap;
            this.threadsOfItsGroup = threadsOfItsGroup;
        }

        void identify(RunSample s, String thread, TransactionRows.Nesting parent) {
            // A sub-result's row may name another thread than its request's, or none
            String key = parent != null ? parent.thread : thread == null ? "" : thread;
            Map<String, String> latest = latestByThread.computeIfAbsent(key, k -> new java.util.HashMap<>());
            if (parent != null) {
                s.parent = latest.get(parent.parent);
            }
            s.id = "r" + (++next);
            latest.put(s.name, s.id);
        }
    }

    /** A parsed record, held so feeding the engine sits outside the parse's catch. */
    private static final class ParsedSample {
        long timestamp;
        long elapsed;
        String label;
        String responseCode;
        boolean success;
        long bytes;
        long sentBytes;
        long connectTime;
        long latency;
        int threads;
        String hostname;
        String message;
        String thread;
        String url;
        String failureMessage;
        long idle;
        /** When it ended: start + elapsed, or an end-stamped row's stamp (its real end). */
        long end;
        long samples = 1;
        long errors = -1;

        /**
         * A row standing for several samples counts as that many, with the failures its ErrorCount
         * column gives, as JMeter's Aggregate Report reads the file (B6): with the columns saved,
         * {@code CSVSaveService} builds a {@code StatisticalSampleResult}, whose
         * {@code setErrorCount} keeps the count. Without them a row is one sample, failed or not.
         */
        void feed(LiveStatisticsEngine engine, TransactionRows.Nesting parent, Rows rows) {
            RunSample s = toRunSample(parent);
            s.threadsOfItsGroup = rows.threadsOfItsGroup;
            if (rows.tap != null) {
                rows.identify(s, thread, parent);
            }
            SampleFeed.feed(engine, s, parent == null ? null : parent.parent);
            if (rows.tap != null) {
                rows.tap.accept(s);
            }
        }

        /**
         * The row in the common format's model (spec 001). Every column the file lacked keeps the value the parser
         * always gave it, and the feed applies the rest: threads only above 0, an ErrorCount only when written.
         */
        RunSample toRunSample(TransactionRows.Nesting parent) {
            RunSample s = new RunSample(label, timestamp, elapsed, success);
            s.end = end;
            s.idle = idle;
            s.code = responseCode;
            s.message = message;
            s.failureMessage = failureMessage;
            s.user = thread;
            s.url = url;
            s.bytes = bytes;
            s.sentBytes = sentBytes;
            s.connect = connectTime;
            s.latency = latency;
            s.samples = samples;
            s.errors = errors >= 0 ? errors : null;
            s.threads = threads > 0 ? threads : null;
            s.hostname = hostname;
            // A transaction row is known by its message; a controller cut off by the test's end has none and stays a
            // request that still nests its requests (TransactionRows)
            s.kind = LiveStatisticsEngine.isTransactionRow(message) ? RunSample.Kind.TRANSACTION : RunSample.Kind.REQUEST;
            s.topLevel = parent == null;
            s.link = parent == null || parent.transaction ? RunSample.Link.TRANSACTION : RunSample.Link.SUBRESULT;
            return s;
        }
    }

    /**
     * Fail loudly when nothing could be parsed. Previously every row was caught, logged at
     * WARN and swallowed, so a JTL written with a non-epoch
     * {@code jmeter.save.saveservice.timestamp_format} produced a completely blank report
     * that looked like a plugin bug rather than a configuration problem.
     */
    private void reportSkippedRecords(File jtlFile, long parsed, long skipped,
                                      List<String> firstErrors) throws IOException {
        if (skipped == 0) {
            return;
        }
        String detail = String.join("; ", firstErrors);
        if (parsed == 0) {
            throw new IOException(String.format(Locale.US,
                    "No usable samples in %s — all %d data rows failed to parse (%s). "
                    + "The usual cause is a non-epoch timeStamp column: this parser needs "
                    + "jmeter.save.saveservice.timestamp_format=ms.",
                    jtlFile.getName(), skipped, detail));
        }
        log.warn("Skipped {} of {} data rows in {} ({})",
                skipped, parsed + skipped, jtlFile.getName(), detail);
    }

    private static String describe(RuntimeException e) {
        String message = e.getMessage();
        return e.getClass().getSimpleName() + (message != null ? " " + message : "");
    }

    private static String stripBom(String header) {
        return !header.isEmpty() && header.charAt(0) == BOM ? header.substring(1) : header;
    }

    /**
     * JMeter can also write results as XML. That yields nonsense headers and then a
     * misleading "Missing required JTL column" error, so name the real problem instead.
     */
    private static void rejectXmlJtl(String headerLine, File jtlFile) throws IOException {
        if (headerLine.trim().startsWith("<")) {
            throw new IOException("XML-format JTL is not supported: " + jtlFile.getName()
                    + ". Re-run with jmeter.save.saveservice.output_format=csv, "
                    + "or convert the file to CSV.");
        }
    }

    /**
     * Read one logical CSV record. A quoted field may contain newlines (JMeter writes
     * multi-line assertion text and response messages), in which case the record spans
     * several physical lines; reading line-by-line split those into phantom samples whose
     * columns were all shifted.
     *
     * @return the record with embedded newlines preserved, or null at end of file
     */
    /**
     * The transactions' rows of the file and which of them generated a parent sample, and which rows are a part of the request
     * before them: a first reading of the file. It splits no record long before the first that may be one of those.
     */
    private static TransactionKinds kindsOfTransactions(File jtlFile, Map<String, Integer> headers, boolean timestampIsStart)
            throws IOException {
        TransactionKinds kinds = new TransactionKinds(headers.containsKey("IdleTime"), timestampIsStart);
        KindsColumns columns = new KindsColumns(headers, timestampIsStart);
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(new FileInputStream(jtlFile), StandardCharsets.UTF_8))) {
            readRecordLines(reader);   // the header
            boolean found = false;
            // The last records before it: among them is the request that it is named after
            Deque<List<String>> before = new ArrayDeque<>();
            int line = 1;
            List<String> lines;
            while ((lines = readRecordLines(reader)) != null) {
                line += lines.size();
                if (!found) {
                    String record = joined(lines);
                    found = record.contains(TransactionRows.MARKER) || FirstSubResults.mayBeIn(record);
                    before.addLast(lines);
                    if (!found) {
                        if (before.size() > RECORDS_BEFORE) {
                            before.removeFirst();
                            kinds.skipped();
                        }
                        continue;
                    }
                    int from = line + 1;
                    for (List<String> each : before) {
                        from -= each.size();
                    }
                    for (List<String> each : before) {
                        columns.read(each, from, kinds);
                        from += each.size();
                    }
                    before.clear();
                } else {
                    columns.read(lines, line + 1 - lines.size(), kinds);
                }
            }
        }
        kinds.done();
        return kinds;
    }

    /** The columns the first reading looks at. */
    private static final class KindsColumns {
        private final int columns;
        private final int start;
        private final int elapsed;
        private final int label;
        private final int code;
        private final int message;
        private final int thread;
        private final int success;
        private final int bytes;
        private final int threads;
        private final int idle;
        private final int latency;
        private final int dataType;
        private final boolean timestampIsStart;

        KindsColumns(Map<String, Integer> headers, boolean timestampIsStart) {
            columns = headers.size();
            start = headers.get("timeStamp");
            elapsed = headers.get("elapsed");
            label = headers.get("label");
            code = headers.get("responseCode");
            message = headers.getOrDefault("responseMessage", -1);
            thread = headers.getOrDefault("threadName", -1);
            success = headers.get("success");
            bytes = headers.getOrDefault("bytes", -1);
            threads = headers.getOrDefault("allThreads", headers.getOrDefault("grpThreads", -1));
            idle = headers.getOrDefault("IdleTime", -1);
            latency = headers.getOrDefault("Latency", -1);
            dataType = headers.getOrDefault("dataType", -1);
            this.timestampIsStart = timestampIsStart;
        }

        /** The record of these lines, or the record of each when they are none together. */
        void read(List<String> lines, int first, TransactionKinds kinds) {
            TransactionKinds.Row row = read(joined(lines), first);
            if (row != null) {
                kinds.read(row);
            } else if (lines.size() > 1) {
                for (int i = 0; i < lines.size(); i++) {
                    row = read(lines.get(i), first + i);
                    if (row != null) {
                        kinds.read(row);
                    }
                }
            }
        }

        /** The record as {@link #consume} reads it, or null when it is none. */
        private TransactionKinds.Row read(String record, int line) {
            String[] fields = parseCsvLine(record);
            if (fields.length < columns) {
                return null;
            }
            try {
                long stamp = Long.parseLong(fields[start].trim());
                long took = Long.parseLong(fields[elapsed].trim());
                long idled = idle < 0 ? 0 : Math.max(0, parseLongSafe(fields[idle]));
                return new TransactionKinds.Row(line, thread < 0 ? "" : fields[thread], fields[label],
                        message < 0 ? "" : fields[message],
                        fields[code], Boolean.parseBoolean(fields[success].trim()), threads < 0 ? -1 : parseIntSafe(fields[threads]),
                        timestampIsStart ? stamp : stamp - took - idled,
                        timestampIsStart ? stamp + Math.max(0, took) + idled : stamp,
                        took, idled, latency < 0 ? 0 : parseLongSafe(fields[latency]), bytes < 0 ? 0 : parseLongSafe(fields[bytes]))
                        .withDataType(dataType < 0 ? null : fields[dataType]);
            } catch (NumberFormatException e) {
                return null;
            }
        }
    }

    private static String readRecord(BufferedReader reader) throws IOException {
        List<String> lines = readRecordLines(reader);
        return lines == null ? null : joined(lines);
    }

    private static String joined(List<String> lines) {
        return lines.size() == 1 ? lines.get(0) : String.join("\n", lines);
    }

    /**
     * Read the physical lines that make up one logical CSV record.
     *
     * <p>The caller gets the individual lines, not just the joined text, because the join is a
     * heuristic: a line with an odd number of quotes is <em>assumed</em> to open a quoted field
     * that a later line closes. A single stray quote in an otherwise ordinary row therefore
     * absorbs the following well-formed rows. Handing back the lines lets the caller parse them
     * separately when the joined record turns out not to be a record at all, instead of
     * discarding hundreds of valid samples as "one malformed row".
     *
     * @return the record's physical lines, or null at end of file
     */
    private static List<String> readRecordLines(BufferedReader reader) throws IOException {
        String line = reader.readLine();
        if (line == null) {
            return null;
        }
        List<String> lines = new ArrayList<>(1);
        lines.add(line);
        if (isBalanced(line)) {
            return lines;
        }

        String next;
        while (lines.size() < MAX_LINES_PER_RECORD && (next = reader.readLine()) != null) {
            lines.add(next);
            if (!isBalanced(next)) {
                // This line closes the open quote (an odd count flips the state back).
                break;
            }
        }
        return lines;
    }

    /** True when the line has an even number of quote characters, i.e. no field left open. */
    private static boolean isBalanced(String line) {
        int quotes = 0;
        for (int i = 0; i < line.length(); i++) {
            if (line.charAt(i) == '"') quotes++;
        }
        return (quotes & 1) == 0;
    }

    private Map<String, Integer> parseHeaders(String headerLine) {
        String[] headers = parseCsvLine(headerLine);
        Map<String, Integer> map = new LinkedHashMap<>();
        for (int i = 0; i < headers.length; i++) {
            map.put(headers[i].trim(), i);
        }
        return map;
    }

    private void validateHeaders(Map<String, Integer> headers) throws IOException {
        String[] required = {"timeStamp", "elapsed", "label", "responseCode", "success"};
        for (String h : required) {
            if (!headers.containsKey(h)) {
                throw new IOException("Missing required JTL column: " + h);
            }
        }
    }

    /**
     * RFC 4180 CSV record splitter. Handles quoted fields containing commas and newlines,
     * and unescapes a doubled quote to a single literal quote — the old toggle-on-every-quote
     * approach dropped {@code ""} entirely, so {@code say ""hi""} became {@code say hi} and a
     * label no longer matched its baseline counterpart.
     */
    static String[] parseCsvLine(String line) {
        // Fast path: no quotes at all, so a plain split is exact and avoids per-char copying.
        if (line.indexOf('"') < 0) {
            return splitUnquoted(line);
        }

        List<String> fields = new ArrayList<>();
        StringBuilder field = new StringBuilder(64);
        boolean inQuotes = false;

        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (inQuotes) {
                if (c != '"') {
                    field.append(c);
                } else if (i + 1 < line.length() && line.charAt(i + 1) == '"') {
                    field.append('"');   // escaped quote
                    i++;
                } else {
                    inQuotes = false;
                }
            } else if (c == '"') {
                inQuotes = true;
            } else if (c == ',') {
                fields.add(field.toString());
                field.setLength(0);
            } else {
                field.append(c);
            }
        }
        fields.add(field.toString());
        return fields.toArray(new String[0]);
    }

    private static String[] splitUnquoted(String line) {
        int colCount = countChar(line, ',') + 1;
        String[] result = new String[colCount];
        int fieldIdx = 0;
        int start = 0;
        for (int i = 0; i < line.length(); i++) {
            if (line.charAt(i) == ',') {
                result[fieldIdx++] = line.substring(start, i);
                start = i + 1;
            }
        }
        result[fieldIdx] = line.substring(start);
        return result;
    }

    private static int countChar(String s, char c) {
        int count = 0;
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) == c) count++;
        }
        return count;
    }

    private static long parseLongSafe(String s) {
        try { return Long.parseLong(s.trim()); }
        catch (NumberFormatException e) { return 0; }
    }

    private static int parseIntSafe(String s) {
        try { return Integer.parseInt(s.trim()); }
        catch (NumberFormatException e) { return 0; }
    }
}
