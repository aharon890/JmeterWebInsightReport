package com.jmeterwebinsightreport.report.exporter;

import com.jmeterwebinsightreport.ConsoleText;
import com.jmeterwebinsightreport.WirCollect;
import com.jmeterwebinsightreport.core.model.ApdexThresholds;
import com.jmeterwebinsightreport.core.model.ReportData;
import com.jmeterwebinsightreport.core.rundata.RunHeader;
import com.jmeterwebinsightreport.core.rundata.RunDataRecorder;
import com.jmeterwebinsightreport.core.stats.LiveStatisticsEngine;
import com.jmeterwebinsightreport.core.rundata.RunDataReader;
import com.jmeterwebinsightreport.core.rundata.RunDataFormat;
import com.jmeterwebinsightreport.core.parser.JtlParser;
import com.jmeterwebinsightreport.report.generator.BooleanSetting;
import com.jmeterwebinsightreport.report.generator.JMeterSaveSettings;
import com.jmeterwebinsightreport.report.generator.ReportArtifacts;
import com.jmeterwebinsightreport.report.generator.ReportConfiguration;
import com.jmeterwebinsightreport.report.generator.WebInsightReportGenerator;
import org.apache.jmeter.util.JMeterUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.IOException;
import java.io.PrintStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * The one rebuild of a report from a finished run's JTL: parse it, read the files beside it (the
 * annotations, the baseline, the server data - a CSV collected here, in-process), generate, and say
 * what was written. {@code jmeter -g} runs it ({@link WebInsightDataExporter}) and so does the
 * listener panel's Rebuild button.
 *
 * <p>The API, in the order a caller uses it:
 * <pre>
 * static ReportData parse(File jtl, ReportConfiguration config, Function&lt;String, String&gt; props) throws IOException
 * static void readCompanionFiles(ReportConfiguration config, File outputDir, File jtl, ReportData parsed,
 *                                Function&lt;String, String&gt; props, PrintStream out, PrintStream err,
 *                                Map&lt;String, String&gt; env, Route route)
 * static ReportArtifacts generateAndAnnounce(ReportConfiguration config, ReportData data, String jtlForNext,
 *                                            PrintStream out, Consumer&lt;String&gt; log) throws IOException
 * static boolean looksLikeJson(File file)
 * static final String[][] CSV_OPTIONS
 * </pre>
 *
 * <p><b>Why it is one class and not two copies.</b> Two copies of "rebuild" drift, and this project
 * has watched it happen: {@code failonassert} was read on the listener path and not at all on the
 * {@code -g} one, so one file and one FAIL exited 1 under {@code -n -t} and 0 under {@code -g -o}
 * ({@code ExitPolicy} exists because of it). So the button does not get a second rebuild that
 * matches the first today; it gets this one.
 *
 * <p><b>What it deliberately does not own</b> is everything that is a policy of the caller rather
 * than a step of the rebuild: where the output directory is and how the configuration is built,
 * {@code PropertyCheck}, the "this run is already reported" skip, the {@code CONFIG ERROR} /
 * {@code INCOMPLETE} / {@code ASSERT FAIL} markers, {@code NonZeroExit} and {@code ExportException}.
 * Those mean something to a process with an exit code and nothing to a button in a GUI session,
 * where arranging an exit code would hang a {@code halt(1)} on the user's JMeter.
 *
 * <p>Properties arrive through a {@code Function<String, String>} and console lines leave through
 * the {@code PrintStream}s the caller hands in, so {@code -g} passes {@code JMeterUtils::getProperty}
 * and {@code System.out}/{@code System.err} - its console is byte for byte what it was before this
 * class existed - and the button passes streams it shows in a dialog.
 */
public final class ReportRebuild {

    private static final Logger log = LoggerFactory.getLogger(ReportRebuild.class);

    /** The reader options for a CSV given as server data, as -J or -q properties, and wir-collect's flag for each. */
    public static final String[][] CSV_OPTIONS = {
            {"step", "--step"}, {"clockoffset", "--clock-offset"}, {"timezone", "--time-zone"}, {"from", "--from"},
            {"layout", "--layout"}, {"columns", "--columns"}, {"csvcolumns", "--csv-columns"},
            {"component", "--component"}, {"env", "--env"},
            // Spec 010: the window every rate query reads. In a CSV a catalogue metric's row is found by its name whatever
            // the window, and the row of an assert's own ${rateWindow} query by the query filled with it.
            {"scrapeinterval", "--scrape-interval"}, {"ratewindow", "--rate-window"}};

    /**
     * Who runs the rebuild, which decides where two of its sentences send the reader. Both are written
     * into the report as the refused payload's reason and shown again wherever that reason is shown, so
     * each must be true for the caller that produced it.
     *
     * <p>Under {@code jmeter -g} the collector's lines are on the console and the annotations file is a
     * property. Under the panel's button the collector's lines were captured and shown in the Rebuild
     * dialog - a JMeter GUI started from a shortcut has no console at all - and the annotations file is
     * a field on the panel. One sentence per caller with one owner, here, rather than the GUI rewriting
     * the {@code -g} sentence after the fact; and the {@code -g} sentences are byte for byte what they
     * were before the button existed.
     */
    public enum Route {
        /** {@code jmeter -g} and Tools &gt; Generate HTML report: a console, and properties. */
        COMMAND_LINE("the wir-collect lines on the console say why",
                "give webinsight.report.serverasserts or webinsight.report.annotations too"),
        /** The listener panel's Rebuild button: a dialog, and the panel's fields. */
        LISTENER_PANEL("the wir-collect lines in the Rebuild dialog say why",
                "name one in the listener's Server Asserts File or Annotations File field (or"
                        + " webinsight.report.serverasserts)"),
        /** {@code build-report}, with no JMeter (spec 001): a console, and its options. */
        BUILD_REPORT("the wir-collect lines on the console say why", "give --serverasserts or --annotations too");

        private final String whyCollectionWasRefused;
        private final String howToGiveAnnotations;

        Route(String whyCollectionWasRefused, String howToGiveAnnotations) {
            this.whyCollectionWasRefused = whyCollectionWasRefused;
            this.howToGiveAnnotations = howToGiveAnnotations;
        }
    }

    /** The server asserts file's property (spec 005). */
    public static final String SERVER_ASSERTS_PROPERTY = "webinsight.report.serverasserts";

    private ReportRebuild() {
    }

    /**
     * {@code sampleresult.timestamp.start} read as {@code JMeterUtils.getPropDefault} reads a boolean:
     * {@code true}/{@code t} or 1 is true, {@code false}/{@code f} or any other number false, and
     * anything else JMeter's default, false. Absent is true: {@code jmeter.properties} ships the
     * line set to true, and a properties source without it here is a test's or a caller's that
     * never loaded JMeter's file, not a JMeter that stamps at the end.
     */
    static boolean stampedAtStart(String value) {
        return jmeterBoolean(value, false);
    }

    /**
     * {@code jmeter.save.saveservice.assertion_results_failure_message}, read as JMeter's HTML report reads it
     * ({@code ErrorsSummaryConsumer}: {@code getPropDefault(..., true)}): whether a failed assertion's message
     * names a 2xx failure's type of error (E1).
     */
    static boolean failureMessageTypesErrors(String value) {
        return jmeterBoolean(value, true);
    }

    /** As {@code JMeterUtils.getPropDefault} reads a boolean, absent read as true (see {@link #stampedAtStart}). */
    private static boolean jmeterBoolean(String value, boolean unreadable) {
        if (value == null) {
            return true;
        }
        String v = value.trim();
        if ("true".equalsIgnoreCase(v) || "t".equalsIgnoreCase(v)) {
            return true;
        }
        if ("false".equalsIgnoreCase(v) || "f".equalsIgnoreCase(v)) {
            return false;
        }
        try {
            return Integer.parseInt(v) == 1;
        } catch (NumberFormatException e) {
            return unreadable;
        }
    }

    /**
     * The JTL parsed as the report reads it: under the configured title, which {@code runId} hashes,
     * with the configured ramp-up excluded, the Apdex thresholds the properties ask for ({@link
     * ApdexThresholds#of}), and the JMeter version in the metadata when there is one to read.
     */
    public static ReportData parse(File jtl, ReportConfiguration config, Function<String, String> props)
            throws IOException {
        JtlParser parser = new JtlParser();
        if (config.getRampUpDurationMillis() > 0) {
            parser.setRampUpDurationMillis(config.getRampUpDurationMillis());
        }

        parser.setApdexThresholds(ApdexThresholds.of(props, config.getIgnoredValues()));

        // The file is read the way JMeter wrote it (B3): sampleresult.timestamp.start=false
        // stamps each row at its end.
        parser.setTimestampIsStart(stampedAtStart(props.apply("sampleresult.timestamp.start")));
        parser.setFailureMessageTypesErrors(failureMessageTypesErrors(
                props.apply("jmeter.save.saveservice.assertion_results_failure_message")));
        parser.setFormat(JMeterSaveSettings.resultsFile());
        RunDataRecorder recorder = null;
        if (ReportConfiguration.writesRunData(props, config.getIgnoredValues())) {
            // The run's samples as run data, beside the report (spec 001, decision 9): every row the parse feeds, with
            // ids and parents, so a report rebuilt from the file is this one
            RunHeader header = new RunHeader(RunHeader.TOOL_JMETER, jmeterVersionOrNull(), config.getReportTitle());
            recorder = RunDataRecorder.open(header, Integer.MAX_VALUE);
            parser.setTransactionsNotKnownTap(count -> header.transactionsNotKnown = count);
            parser.setSampleTap(recorder::sample);
            config.setRunDataRecorder(recorder);
        }

        ReportData reportData;
        try {
            reportData = parser.parse(jtl, config.getReportTitle());
        } catch (IOException | RuntimeException e) {
            if (recorder != null) {
                recorder.discard();
                config.setRunDataRecorder(null);
            }
            throw e;
        }

        try {
            String version = JMeterUtils.getJMeterVersion();
            if (version != null) {
                reportData.getMetadata().setJmeterVersion(version);
            }
        } catch (Exception | LinkageError e) {
            // JMeterUtils may not be available: its absence is an Error, not an exception
        }
        return reportData;
    }

    /**
     * Run data parsed as the report reads it (spec 001): through the same engine, with the same ramp-up, Apdex
     * thresholds and error typing a JTL's parse takes from the properties. The title is the run record's test name,
     * which the run's identity hashes, so a {@code webinsight.report.title} that says otherwise is refused rather
     * than given another run's identity. The tool, what it does not measure and its own records go into the data.
     */
    public static ReportData parseRunData(File runData, ReportConfiguration config, Function<String, String> props)
            throws IOException {
        LiveStatisticsEngine engine = new LiveStatisticsEngine();
        engine.setRampUpDurationMillis(Math.max(0, config.getRampUpDurationMillis()));
        engine.setApdexThresholds(ApdexThresholds.of(props, config.getIgnoredValues()));
        RunDataReader reader = new RunDataReader();
        reader.setFailureMessageTypesErrors(failureMessageTypesErrors(
                props.apply("jmeter.save.saveservice.assertion_results_failure_message")));
        RunDataReader.Result read = reader.read(runData, engine);
        for (String problem : read.problems) {
            log.warn("Run data {}: {}", runData.getName(), problem);
        }
        String title = props.apply("webinsight.report.title");
        if (title != null && !title.trim().isEmpty() && !title.equals(read.header.testName)) {
            throw new IOException("webinsight.report.title \"" + title + "\" is not this run's test name \""
                    + read.header.testName + "\", which its run data records and its identity (runId) hashes -"
                    + " leave the title out, or write the run data under that name");
        }
        config.setReportTitle(read.header.testName);
        return RunDataReader.reportOf(read, engine);
    }

    private static String jmeterVersionOrNull() {
        try {
            return JMeterUtils.getJMeterVersion();
        } catch (Exception | LinkageError e) {
            return null;
        }
    }

    /**
     * Puts the run data recorded during the parse beside the report (spec 001, decision 9), and says where. A file
     * that could not be written is the run's {@code runDataProblem}: its caller prints INCOMPLETE and decides, by
     * {@code failonerror}, whether that fails the run, as for any other artifact.
     */
    static void publishRunData(ReportConfiguration config, ReportArtifacts artifacts, PrintStream out) {
        RunDataRecorder recorder = config.getRunDataRecorder();
        if (recorder == null) {
            return;
        }
        config.setRunDataRecorder(null);
        if (artifacts.html() == null) {
            recorder.discard();
            return;
        }
        try {
            File written = recorder.publish(artifacts.outputDirectory(), artifacts.html().getName());
            out.println(ConsoleText.line("Run data: " + written.getPath()));
            log.info("Run data written: {}", written.getAbsolutePath());
        } catch (IOException e) {
            config.setRunDataProblem(e.getMessage());
            log.warn("Run data not written: {}", e.getMessage());
        }
    }

    /**
     * The report's configuration from any source of properties: JMeter's on {@code -g}, the command line's on
     * {@code build-report} (spec 001), so the two paths read every setting by one set of rules (constitution VI).
     * It lives here, not in the exporter, because loading the exporter loads JMeter's AbstractDataExporter.
     *
     * @param ignored where a value that is ignored is said, by this method and by every later step that reads a
     *                setting ({@link ReportConfiguration#getIgnoredValues})
     */
    public static ReportConfiguration configuration(File outputDir, Function<String, String> props,
                                                    Consumer<String> ignored) {
        ReportConfiguration config = new ReportConfiguration();
        config.setProperties(props);
        config.setIgnoredValues(ignored);
        config.setOutputDirectory(outputDir);

        // The title is invisible to this exporter for exactly the same reason the filename was:
        // WebInsightReport.reportTitle is a test-element property. So when both generators ran,
        // the duplicate report carried the DEFAULT title while the listener's carried the
        // configured one — the two artifacts of one run disagreeing on the name of the test.
        String title = firstNonEmpty(props.apply(WebInsightDataExporter.RESOLVED_TITLE_PROPERTY),
                props.apply("webinsight.report.title"));
        if (title != null && !title.isEmpty()) {
            config.setReportTitle(title);
        }

        String filename = props.apply("webinsight.report.filename");
        if (filename != null && !filename.isEmpty()) {
            config.setReportFilename(filename);
        }

        String baseline = props.apply("webinsight.report.baseline");
        if (baseline != null && !baseline.isEmpty()) {
            config.setBaselineJtlFile(new File(baseline));
        }

        // -J first, then whatever the listener judged against in this same JVM. The second half
        // is the GUI/JMX case, which no property on this path can otherwise reach: precedence is
        // the same as everywhere else, so an explicit -J still wins.
        String annotations = props.apply("webinsight.report.annotations");
        if (annotations == null || annotations.isEmpty()) {
            annotations = props.apply(WebInsightDataExporter.RESOLVED_ANNOTATIONS_PROPERTY);
            if (annotations != null && !annotations.isEmpty()) {
                log.info("Judging against the annotations file the listener used: {}", annotations);
            }
        }
        if (annotations != null && !annotations.isEmpty()) {
            config.setAnnotationsFile(new File(annotations));
        }

        // The server asserts file (spec 005), by the same rule: -J first, then the listener's in this JVM. Never
        // auto-detected, like the server data below.
        String serverAsserts = props.apply(SERVER_ASSERTS_PROPERTY);
        if (serverAsserts == null || serverAsserts.isEmpty()) {
            serverAsserts = props.apply(WebInsightDataExporter.RESOLVED_SERVER_ASSERTS_PROPERTY);
            if (serverAsserts != null && !serverAsserts.isEmpty()) {
                log.info("Judging against the server asserts file the listener used: {}", serverAsserts);
            }
        }
        if (serverAsserts != null && !serverAsserts.isEmpty()) {
            config.setServerAssertsFile(new File(serverAsserts));
        }

        // The server-metrics payload wir-collect wrote between the run and this report. No
        // auto-detection: -g -o refuses a non-empty output directory, so there is nowhere a
        // payload could be detected in; the path is explicit or there is none.
        String serverMetrics = props.apply("webinsight.report.servermetrics");
        if (serverMetrics != null && !serverMetrics.isEmpty()) {
            config.setServerMetricsFile(new File(serverMetrics));
        }

        String rampUp = props.apply("webinsight.report.rampup");
        if (rampUp != null && !rampUp.isEmpty()) {
            try {
                config.setRampUpDurationMillis(Long.parseLong(rampUp));
            } catch (NumberFormatException e) {
                ignored.accept("Ignoring invalid webinsight.report.rampup '" + rampUp + "': it is not a whole number of"
                        + " milliseconds — no ramp-up is left out");
            }
        }

        // Same flag the listener honours. Without this the documented -J property silently
        // did nothing in -g -o mode, which is the mode most likely to hit a payload big
        // enough to want it.
        //
        // There is no GUI or JMX surface on this path — the exporter runs outside the test plan
        // — so "unset" means off for both of these. The warning still matters: it is the only
        // way an operator learns that -Jwebinsight.report.junit=yes did nothing, so it is said on the console (F-180).
        String externalProp = props.apply("webinsight.report.externaldata");
        warnIfNotBoolean("webinsight.report.externaldata", externalProp, ignored);
        config.setExternalDataMode(BooleanSetting.parse(externalProp).orElse(false));

        String junitProp = props.apply("webinsight.report.junit");
        warnIfNotBoolean("webinsight.report.junit", junitProp, ignored);
        config.setGenerateJunitXml(BooleanSetting.parse(junitProp).orElse(false));

        // Same property, same validation as the listener — `-g -o` is the mode most likely to
        // handle a payload big enough to want it tuned.
        String thresholdWarning = config.applyExternalDataThreshold(
                props.apply("webinsight.report.externaldata.threshold"));
        if (thresholdWarning != null) {
            ignored.accept(thresholdWarning);
        }

        return config;
    }

    /** @see BooleanSetting#warningFor */
    private static void warnIfNotBoolean(String propertyName, String raw, Consumer<String> ignored) {
        // No test element on this path, so there is nothing for an unrecognised value to fall
        // through TO - unlike the listener, where the GUI checkbox is still standing.
        String warning = BooleanSetting.warningFor(propertyName, raw,
                "and there is no GUI or JMX field on the -g -o path to fall back to, so this "
                        + "setting is off for this run");
        if (warning != null) {
            ignored.accept(warning);
        }
    }

    /** First of the two that is neither null nor empty, or null. */
    private static String firstNonEmpty(String preferred, String fallback) {
        if (preferred != null && !preferred.isEmpty()) {
            return preferred;
        }
        return fallback != null && !fallback.isEmpty() ? fallback : null;
    }

    /**
     * The files this run reads beside its own settings, in the order one needs the other: the
     * annotations and baseline auto-detected in the output directory first, then the server data,
     * because collecting a CSV reads the annotations file to know what to collect. Collected first,
     * a CSV given beside an auto-detected annotations file was refused as having none.
     * {@code parsed} is this run's parse of {@code jtl}, which the collection reuses (null: the
     * collector parses the file itself). {@code route} is who asked, so a refusal names where its
     * explanation actually is.
     */
    public static void readCompanionFiles(ReportConfiguration config, File outputDir, File jtl, ReportData parsed,
                                          Function<String, String> props, PrintStream out, PrintStream err,
                                          Map<String, String> env, Route route) {
        autoDetectCompanionFiles(config, outputDir);
        collectServerCsvIfGiven(config, jtl, parsed, props, out, err, env, route);
    }

    /**
     * Generate the report and say so: the success marker to the log, the console summary and the
     * marker to {@code out}, then the NEXT line to {@code out} and the log when there is one. Then
     * the temporary payload the collection wrote, if it wrote one, is deleted - whether or not the
     * generation got that far.
     *
     * <p>A run that was judged and whose report then failed has its verdict line written to {@code out} before what
     * was thrown goes on to the caller, which fails the build for it.
     *
     * <p>The same emitters as the listener, from the same strings, so the ingestion paths cannot
     * drift apart in what they report. One line to the log (the generator's intent line already
     * itemises every artifact), the block to {@code out}.
     *
     * @param jtlForNext the JTL as the NEXT line names it ({@code /} separators), or null
     * @param log        where the marker and the NEXT line are logged; null logs nothing
     */
    public static ReportArtifacts generateAndAnnounce(ReportConfiguration config, ReportData data,
                                                      String jtlForNext, PrintStream out, Consumer<String> log)
            throws IOException {
        WebInsightReportGenerator generator = new WebInsightReportGenerator(config);
        boolean announced = false;
        try {
            ReportArtifacts artifacts = generator.generateReport(data);
            publishRunData(config, artifacts, out);
            if (log != null) {
                log.accept(artifacts.successMarker());
            }
            out.println(ConsoleText.line(artifacts.consoleSummary()));
            announced = true;
            out.println(ConsoleText.line(artifacts.successMarker()));
            String next = artifacts.nextStepsLine(jtlForNext);
            if (next != null) {
                out.println(ConsoleText.line(next));
                if (log != null) {
                    log.accept(next);
                }
            }
            return artifacts;
        } catch (Throwable thrown) {
            try {
                if (!announced && generator.judged() != null) {
                    out.println(ConsoleText.line(generator.judged().verdictLine()));
                }
            } catch (Error noMemory) {
                // What was thrown first says more.
            }
            throw thrown;
        } finally {
            deleteCollectedPayload(config);
            RunDataRecorder unpublished = config.getRunDataRecorder();
            if (unpublished != null) {
                // The report it was recorded for was not written
                config.setRunDataRecorder(null);
                unpublished.discard();
            }
        }
    }

    /**
     * The payload the collection wrote is this rebuild's scratch, read once by the generator and
     * worth nothing after: the report embeds what it needs. Only that file - never a
     * {@code server-metrics.json} a user gave as server data, which {@link ReportConfiguration}
     * keeps apart by never recording it as collected.
     */
    private static void deleteCollectedPayload(ReportConfiguration config) {
        File collected = config.getCollectedServerPayload();
        if (collected == null) {
            return;
        }
        config.setCollectedServerPayload(null);
        if (collected.exists() && !collected.delete()) {
            log.debug("Could not delete the temporary server payload {} - it goes when the JVM exits", collected);
        }
    }

    /**
     * Auto-detect report-annotations.json and baseline.jtl in the output directory. A baseline, found or given, is a
     * JMeter results file or run data of any tool, on a run of any tool (spec 004, which lifted spec 001's decision 6).
     */
    private static void autoDetectCompanionFiles(ReportConfiguration config, File outputDir) {
        if (config.getAnnotationsFile() == null) {
            File autoAnnotations = new File(outputDir, "report-annotations.json");
            if (autoAnnotations.exists()) {
                config.setAnnotationsFile(autoAnnotations);
                log.warn("{}", ReportConfiguration.annotationsAutoDetectWarning(autoAnnotations));
            }
        }

        if (config.getBaselineJtlFile() == null) {
            File autoBaseline = new File(outputDir, "baseline.jtl");
            if (autoBaseline.exists()) {
                config.setBaselineJtlFile(autoBaseline);
                log.info("Auto-detected baseline JTL: {}", autoBaseline.getAbsolutePath());
            }
        }
    }

    /**
     * When the server data names a CSV rather than a wir-collect payload, collect it here,
     * in-process, with the collector's own code ({@link WirCollect#run}): every check, refusal and
     * console line the collector has, no second grammar. The run's window, identity and ramp-up come
     * from this very JTL and title, so there is no --test-name or second --rampup to get wrong. The
     * JTL is not read again: {@code parsed}, this report's own parse of it under its title, is handed
     * to the collector ({@link WirCollect#run(String[], ReportData, PrintStream, PrintStream, Map)}),
     * whose window and runId derive from exactly the fields its own parse would give (null: the
     * collector parses the file). The payload goes to a temporary file that this report then reads
     * and {@link #generateAndAnnounce} deletes; a CSV the collector refuses becomes a refused payload
     * - said, never fatal by default (decision B).
     *
     * <p>A relative path that does not exist where JMeter runs is looked up beside the JTL, so a
     * properties file with relative names works from JMeter's own Generate HTML report dialog too.
     *
     * <p>The two refusals that send the reader somewhere - to the collector's lines, to the annotations
     * input - say where through {@code route}: the console and a property for {@code -g}, the Rebuild
     * dialog and the panel's field for the button.
     */
    static void collectServerCsvIfGiven(ReportConfiguration config, File jtlFile, ReportData parsed,
                                        Function<String, String> props, PrintStream out, PrintStream err,
                                        Map<String, String> env, Route route) {
        File given = config.getServerMetricsFile();
        if (given == null) {
            return;
        }
        if (!given.exists() && !given.isAbsolute() && jtlFile != null && jtlFile.getAbsoluteFile().getParentFile() != null) {
            File besideJtl = new File(jtlFile.getAbsoluteFile().getParentFile(), given.getPath());
            if (besideJtl.exists()) {
                given = besideJtl;
                config.setServerMetricsFile(given);
            }
        }
        if (!given.isFile() || looksLikeJson(given)) {
            return;   // a payload, or a missing file: the loader says which, as it always has
        }
        // The file that declares the server asserts (spec 005): the server asserts file when one is named, else the
        // annotations file, as before. wir-collect reads only the serverMetrics block of the file it is handed.
        File declaring = config.getServerAssertsFile() != null ? config.getServerAssertsFile()
                : config.getAnnotationsFile();
        if (declaring == null) {
            config.setServerMetricsFile(null);
            config.setServerDataProblem("the server data " + given.getName() + " is a CSV, and no server asserts file"
                    + " or annotations file says what to read from it - " + route.howToGiveAnnotations);
            return;
        }
        List<String> args = new ArrayList<>(Arrays.asList(
                RunDataFormat.isRunDataFile(jtlFile) ? "--run-data" : "--jtl", jtlFile.getAbsolutePath(),
                "--annotations", declaring.getPath(),
                "--csv", given.getPath(), "--no-wait",
                "--collected-at", java.time.Instant.ofEpochMilli(given.lastModified()).toString()));
        File payload;
        try {
            payload = File.createTempFile("wir-server-metrics-", ".json");
            // A backstop only: generateAndAnnounce deletes it once the report has read it.
            payload.deleteOnExit();
        } catch (IOException e) {
            config.setServerMetricsFile(null);
            config.setServerDataProblem("the server CSV " + given.getName() + " could not be collected: "
                    + ReportArtifacts.describe(e));
            return;
        }
        args.add("--out");
        args.add(payload.getPath());
        if (config.getReportTitle() != null && !config.getReportTitle().isEmpty()) {
            args.add("--test-name");
            args.add(config.getReportTitle());
        }
        if (config.getRampUpDurationMillis() > 0) {
            args.add("--rampup");
            args.add(String.valueOf(config.getRampUpDurationMillis()));
        }
        // The files the collector is handed, which its refusal may name by a local path (D5).
        List<String> paths = new ArrayList<>(Arrays.asList(jtlFile.getAbsolutePath(),
                declaring.getPath(), given.getPath(), payload.getPath()));
        for (String[] option : CSV_OPTIONS) {
            String value = props.apply("webinsight.report.servermetrics." + option[0]);
            if (value != null && !value.trim().isEmpty()) {
                args.add(option[1]);
                args.add(value.trim());
                if ("columns".equals(option[0])) {
                    paths.add(value.trim());
                }
            }
        }
        // Its lines still go to err as they come; a copy is kept for the refusal.
        java.io.ByteArrayOutputStream said = new java.io.ByteArrayOutputStream();
        PrintStream collectorErr = new PrintStream(new java.io.OutputStream() {
            @Override
            public void write(int b) {
                err.write(b);
                said.write(b);
            }

            @Override
            public void write(byte[] b, int off, int len) {
                err.write(b, off, len);
                said.write(b, off, len);
            }

            @Override
            public void flush() {
                err.flush();
            }
        }, true);
        int code;
        try {
            code = WirCollect.run(args.toArray(new String[0]), parsed, out, collectorErr, env);
        } catch (OutOfMemoryError e) {
            collectorErr.println(ConsoleText.ascii("wir-collect: ran out of memory reading " + given.getName()
                    + " - give JMeter more heap (JVM_ARGS=-Xmx2g) or export a narrower window"));
            code = 1;
        } catch (RuntimeException e) {
            // A fault in the collector costs the Server tab, never the client report (decision B):
            // uncaught, it reached the exporter as an ExportException and no report was written.
            collectorErr.println(ConsoleText.ascii("wir-collect: could not collect " + given.getName() + " - "
                    + ReportArtifacts.describe(e)));
            code = 1;
        }
        collectorErr.flush();
        if (code == 0) {
            config.setServerMetricsFile(payload);
            config.setCollectedServerPayload(payload);
        } else {
            // Nothing was written into it, and nothing will read it: the empty file createTempFile
            // made goes now rather than at the JVM's exit, which in a GUI JMeter is hours away.
            payload.delete();
            config.setServerMetricsFile(null);
            String refusal = refusalOf(new String(said.toByteArray(), java.nio.charset.Charset.defaultCharset()), paths);
            config.setServerDataProblem("the server CSV " + given.getName() + " could not be collected"
                    + (refusal != null ? ": " + refusal : " - " + route.whyCollectionWasRefused));
        }
    }

    /**
     * The collector's refusal in what it wrote on err: its last {@code wir-collect:} line (findings come
     * before it, and a flag refusal's usage lines after it are not the collector's), without that prefix,
     * and with every one of {@code paths} it names reduced to its file name (D5). It becomes the refused
     * payload's reason, which the page, the CI/CD JSON and JUnit print, and the published page names no
     * local path ({@code report_local_path}); the console line keeps the path. Null when no line is the
     * collector's: the caller then points at where its lines went.
     *
     * @param paths the files the collector was handed, as handed: each is matched as written, absolute,
     *              and canonical, in either separator, spelt as the console spells it
     */
    static String refusalOf(String said, List<String> paths) {
        String last = null;
        for (String line : said.split("\r?\n")) {
            if (line.startsWith("wir-collect: ")) {
                last = line.substring("wir-collect: ".length());
            }
        }
        if (last == null) {
            return null;
        }
        Map<String, String> names = new java.util.TreeMap<>((a, b) -> a.length() != b.length()
                ? b.length() - a.length() : a.compareTo(b));   // longest first: a path before its own tail
        for (String path : paths) {
            if (path == null || path.isEmpty()) {
                continue;
            }
            String name = path.substring(Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\')) + 1);
            List<String> forms = new ArrayList<>(Arrays.asList(path, new File(path).getAbsolutePath()));
            try {
                forms.add(new File(path).getCanonicalPath());
            } catch (IOException e) {
                // the other spellings still apply
            }
            for (String form : forms) {
                for (String spelt : Arrays.asList(form, form.replace('\\', '/'), form.replace('/', '\\'))) {
                    String ascii = ConsoleText.ascii(spelt);
                    if (!ascii.equals(name)) {
                        names.put(ascii, ConsoleText.ascii(name));
                    }
                }
            }
        }
        for (Map.Entry<String, String> e : names.entrySet()) {
            last = last.replace(e.getKey(), e.getValue());
        }
        return last;
    }

    /** True when the file's first non-blank character (after a BOM) opens a JSON object. */
    public static boolean looksLikeJson(File file) {
        try (java.io.Reader in = new java.io.InputStreamReader(new java.io.FileInputStream(file),
                java.nio.charset.StandardCharsets.UTF_8)) {
            int c;
            while ((c = in.read()) != -1) {
                if (c == 0xFEFF || Character.isWhitespace(c)) {
                    continue;
                }
                return c == '{';
            }
        } catch (IOException e) {
            return true;   // unreadable: let the loader say so, in its words
        }
        return true;
    }
}
