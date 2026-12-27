package com.jmeterwebinsightreport.report.generator;

import com.jmeterwebinsightreport.core.filter.SamplerFilterConfig;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Configuration for the Web Insight Report — output directory, title, and the rest.
 * Populated from JMeter properties or GUI configuration panel.
 */
public class ReportConfiguration {

    private static final Logger log = LoggerFactory.getLogger(ReportConfiguration.class);

    /** Where a setting's value that is ignored is said. */
    private Consumer<String> ignoredValues = log::warn;

    /**
     * Where a setting's value that is ignored is said: jmeter.log, the listener's channel, unless the route reads its
     * settings where the console is what the tester sees ({@link PropertyCheck#ignoredValues}).
     */
    public Consumer<String> getIgnoredValues() {
        return ignoredValues;
    }

    public void setIgnoredValues(Consumer<String> ignoredValues) {
        this.ignoredValues = ignoredValues;
    }

    /**
     * The properties this run was configured from: the command line's outside JMeter, JMeter's inside it. Never
     * {@code JMeterUtils} when JMeter is not there: its absence is an Error, not an exception (finding 13).
     */
    public Function<String, String> getProperties() {
        return properties != null ? properties : ReportConfiguration::jmeterProperty;
    }

    public void setProperties(Function<String, String> properties) {
        this.properties = properties;
    }

    private static String jmeterProperty(String key) {
        try {
            return org.apache.jmeter.util.JMeterUtils.getProperty(key);
        } catch (LinkageError | RuntimeException e) {
            return null;
        }
    }

    private File outputDirectory;
    private String reportTitle = "JMeter Web Insight Report";
    private String reportFilename;
    private SamplerFilterConfig filterConfig = new SamplerFilterConfig();
    private File annotationsFile;
    private File serverAssertsFile;
    private File baselineJtlFile;
    private long rampUpDurationMillis;
    private boolean externalDataMode;
    private long externalDataThreshold = 10_000_000;
    private boolean generateJunitXml = false;
    public ReportConfiguration() {
    }

    public File getOutputDirectory() {
        return outputDirectory;
    }

    public void setOutputDirectory(File outputDirectory) {
        this.outputDirectory = outputDirectory;
    }

    public String getReportTitle() {
        return reportTitle;
    }

    public void setReportTitle(String reportTitle) {
        this.reportTitle = reportTitle;
    }

    public String getReportFilename() {
        return reportFilename;
    }

    public void setReportFilename(String reportFilename) {
        this.reportFilename = reportFilename;
    }

    public SamplerFilterConfig getFilterConfig() {
        return filterConfig;
    }

    public void setFilterConfig(SamplerFilterConfig filterConfig) {
        this.filterConfig = filterConfig;
    }

    public File getAnnotationsFile() {
        return annotationsFile;
    }

    public void setAnnotationsFile(File annotationsFile) {
        this.annotationsFile = annotationsFile;
    }

    /**
     * The server asserts file ({@code webinsight.report.serverasserts}, spec 005), or null: a document whose
     * {@code serverMetrics} block is read beside the annotations file, as if it were in it. Never auto-detected,
     * like the server data: a wrong path must be loud.
     */
    public File getServerAssertsFile() {
        return serverAssertsFile;
    }

    public void setServerAssertsFile(File serverAssertsFile) {
        this.serverAssertsFile = serverAssertsFile;
    }

    public File getBaselineJtlFile() {
        return baselineJtlFile;
    }

    public void setBaselineJtlFile(File baselineJtlFile) {
        this.baselineJtlFile = baselineJtlFile;
    }

    /**
     * The {@code server-metrics.json} a collector wrote for this run, or null.
     *
     * <p>From {@code -Jwebinsight.report.servermetrics} only. Unlike the annotations and the
     * baseline there is no auto-detection: under {@code -g -o} the output directory must be
     * empty, so there is nowhere a payload could be found, and a path that is wrong must be
     * loud rather than silently absent.
     */
    private File serverMetricsFile;
    /** Where the report reads its properties (spec 001, research R5): JMeter's, or a command's. */
    private Function<String, String> properties;
    /** The run data being recorded beside the report ({@code webinsight.report.rundata}), or null. */
    private com.jmeterwebinsightreport.core.rundata.RunDataRecorder runDataRecorder;
    /** Why the run data could not be written beside the report, or null. */
    private String runDataProblem;

    public com.jmeterwebinsightreport.core.rundata.RunDataRecorder getRunDataRecorder() {
        return runDataRecorder;
    }

    public void setRunDataRecorder(com.jmeterwebinsightreport.core.rundata.RunDataRecorder runDataRecorder) {
        this.runDataRecorder = runDataRecorder;
    }

    public String getRunDataProblem() {
        return runDataProblem;
    }

    public void setRunDataProblem(String runDataProblem) {
        this.runDataProblem = runDataProblem;
    }

    /**
     * {@code webinsight.report.rundata}: whether the run's samples are written beside the report (decision 9).
     *
     * @param ignored where a value that is neither {@code true} nor {@code false} is said (F-093). The sentence names
     *                no GUI field to fall back to, as this setting has none.
     */
    public static boolean writesRunData(Function<String, String> props, Consumer<String> ignored) {
        String raw = props.apply("webinsight.report.rundata");
        String warning = BooleanSetting.warningFor("webinsight.report.rundata", raw,
                "so this run's data is not written beside the report");
        if (warning != null) {
            ignored.accept(warning);
        }
        return BooleanSetting.parse(raw).orElse(false);
    }

    /**
     * Why the server data given to this -g run could not be collected in-process (a CSV
     * WirCollect refused), or null. Becomes a refused payload: said, never fatal by default.
     */
    private String serverDataProblem;

    /**
     * The temporary payload the in-process collection of a CSV wrote for this report, or null - also
     * null when the server data is a payload somebody gave us, which is theirs and never deleted.
     *
     * <p>Kept apart from {@link #getServerMetricsFile()}, which points at the same file once the
     * collection succeeded, because that one cannot say whose the file is. The rebuild deletes this
     * one as soon as the report has read it: {@code deleteOnExit} alone kept one file per rebuild for
     * as long as the JVM lived, which in a GUI JMeter is the whole working day.
     */
    private File collectedServerPayload;

    public File getCollectedServerPayload() {
        return collectedServerPayload;
    }

    public void setCollectedServerPayload(File collectedServerPayload) {
        this.collectedServerPayload = collectedServerPayload;
    }

    public String getServerDataProblem() {
        return serverDataProblem;
    }

    public void setServerDataProblem(String serverDataProblem) {
        this.serverDataProblem = serverDataProblem;
    }

    public File getServerMetricsFile() {
        return serverMetricsFile;
    }

    public void setServerMetricsFile(File serverMetricsFile) {
        this.serverMetricsFile = serverMetricsFile;
    }

    public long getRampUpDurationMillis() {
        return rampUpDurationMillis;
    }

    public void setRampUpDurationMillis(long rampUpDurationMillis) {
        this.rampUpDurationMillis = rampUpDurationMillis;
    }

    public boolean isExternalDataMode() {
        return externalDataMode;
    }

    public void setExternalDataMode(boolean externalDataMode) {
        this.externalDataMode = externalDataMode;
    }

    public long getExternalDataThreshold() {
        return externalDataThreshold;
    }

    public void setExternalDataThreshold(long externalDataThreshold) {
        this.externalDataThreshold = externalDataThreshold;
    }

    /**
     * Apply a {@code webinsight.report.externaldata.threshold} value, keeping the default when it
     * is unusable.
     *
     * <p>Lives here rather than in each ingestion path so the listener and the {@code -g -o}
     * exporter cannot disagree about what a bad value means. A zero or negative threshold would
     * force external mode for every run, including an empty one, so it is rejected the way
     * {@code webinsight.error.body.maxsize} rejects negatives: warn and keep the default.
     *
     * @return a warning to log, or null when the value was absent or applied cleanly
     */
    public String applyExternalDataThreshold(String configured) {
        if (configured == null || configured.trim().isEmpty()) {
            return null;
        }
        try {
            long value = Long.parseLong(configured.trim());
            if (value <= 0) {
                return "Ignoring webinsight.report.externaldata.threshold '" + configured
                        + "': it must be greater than 0 — keeping " + externalDataThreshold;
            }
            this.externalDataThreshold = value;
            return null;
        } catch (NumberFormatException e) {
            return "Ignoring invalid webinsight.report.externaldata.threshold '" + configured
                    + "' — keeping " + externalDataThreshold;
        }
    }

    public boolean isGenerateJunitXml() {
        return generateJunitXml;
    }

    public void setGenerateJunitXml(boolean generateJunitXml) {
        this.generateJunitXml = generateJunitXml;
    }

    /**
     * The warning for an annotations file picked up from the output directory nobody named.
     *
     * <p>At WARN, and worded the way the baseline auto-detect already is, because this is the
     * more consequential of the two. An annotations file is an <em>input</em> being read out of
     * an <em>output</em> directory: in a shared directory, someone else's thresholds silently
     * decide your run's gate verdict. The report then states PASS or FAIL on rules the operator
     * never wrote and cannot see, which violates the governing invariant more quietly than wrong
     * charts do — a wrong number at least looks like a number, whereas a wrong verdict looks
     * exactly like a right one.
     *
     * <p>Shared between the two ingestion paths so the wording cannot drift, and returned as a
     * String rather than logged here because that is the only form a unit test can assert on.
     */
    public static String annotationsAutoDetectWarning(File annotationsFile) {
        return "Auto-detected an annotations file and applying it: "
                + annotationsFile.getAbsolutePath()
                + " — its assertions will decide this run's gate verdict. Delete it or set "
                + "-Jwebinsight.report.annotations to control this.";
    }
}
