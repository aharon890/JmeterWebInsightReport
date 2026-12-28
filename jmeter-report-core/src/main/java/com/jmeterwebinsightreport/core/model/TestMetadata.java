package com.jmeterwebinsightreport.core.model;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.util.Collections;
import java.util.Map;

/**
 * Metadata about the test execution — name, start/end times, duration, thread counts, etc.
 */
public class TestMetadata {

    private String testName;
    private Instant startTime;
    private Instant endTime;
    private long durationMillis;
    private SecondRun secondRun;
    private int totalThreads;
    private boolean totalThreadsKnown = true;
    private boolean computersApart;
    private int transactionsNotKnown;
    private Map<String, Long> samplesWithNoEnd = Collections.emptyMap();
    private boolean wholeRunHasOneWithNoEnd;
    /** long, not int: (int) casting the engine's AtomicLong overflowed silently past
     *  2^31 samples — reachable on a multi-day soak at high rate. */
    private long totalSamples;
    private long totalErrors;
    private String jmeterVersion;
    /** The tool that recorded the samples, on a run that is not JMeter's (spec 001); null on a JMeter run. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private String toolName;
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private String toolVersion;
    /** Sample fields the tool does not record, which read "not measured"; null when it records all. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private java.util.List<String> notMeasured;
    /** "s" when the tool's file had whole-second times; null for milliseconds. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private String timeResolution;
    private String reportGeneratedAt;
    private String reportGeneratedAtIso;
    private long rampUpDurationMillis;

    public TestMetadata() {
    }

    // TODO: Populate from JMeter's SampleContext / ReportGenerator data

    public String getTestName() {
        return testName;
    }

    public void setTestName(String testName) {
        this.testName = testName;
    }

    public Instant getStartTime() {
        return startTime;
    }

    public void setStartTime(Instant startTime) {
        this.startTime = startTime;
    }

    public Instant getEndTime() {
        return endTime;
    }

    public void setEndTime(Instant endTime) {
        this.endTime = endTime;
    }

    public long getDurationMillis() {
        return durationMillis;
    }

    public void setDurationMillis(long durationMillis) {
        this.durationMillis = durationMillis;
    }

    /** What shows that a results file holds more than one run, written one behind the other, or null. */
    @JsonIgnore
    public SecondRun getSecondRun() {
        return secondRun;
    }

    public void setSecondRun(SecondRun secondRun) {
        this.secondRun = secondRun;
    }

    public int getTotalThreads() {
        return totalThreads;
    }

    public void setTotalThreads(int totalThreads) {
        this.totalThreads = totalThreads;
    }

    /**
     * False when the samples are of several engines and the data does not tell them apart, so their threads cannot be
     * added up: {@link #getTotalThreads()} is no measure of the run then.
     */
    @JsonIgnore
    public boolean isTotalThreadsKnown() {
        return totalThreadsKnown;
    }

    public void setTotalThreadsKnown(boolean totalThreadsKnown) {
        this.totalThreadsKnown = totalThreadsKnown;
    }

    /**
     * True when the samples name several computers and do not show that all of them ran at the same time:
     * {@link #getTotalThreads()} adds up only those that did, and is too low if all were engines of one run.
     */
    @JsonIgnore
    public boolean isComputersApart() {
        return computersApart;
    }

    public void setComputersApart(boolean computersApart) {
        this.computersApart = computersApart;
    }

    /**
     * For how many of its transactions and requests a results file does not show whether the samples after them ran inside
     * them: they may be counted twice, or not at all.
     */
    @JsonIgnore
    public int getTransactionsNotKnown() {
        return transactionsNotKnown;
    }

    public void setTransactionsNotKnown(int transactionsNotKnown) {
        this.transactionsNotKnown = transactionsNotKnown;
    }

    /**
     * How many samples JMeter wrote without an end, by name. Their time is 0 minus their start, a huge negative one, and
     * it is in the average, the minimum and the standard deviation as it is in JMeter's own reports.
     */
    @JsonIgnore
    public Map<String, Long> getSamplesWithNoEnd() {
        return samplesWithNoEnd;
    }

    /** Whether one of {@link #getSamplesWithNoEnd()} is a sample of the whole run, not a part of another one. */
    @JsonIgnore
    public boolean isWholeRunHasOneWithNoEnd() {
        return wholeRunHasOneWithNoEnd;
    }

    public void setSamplesWithNoEnd(Map<String, Long> samplesWithNoEnd, boolean wholeRunHasOneWithNoEnd) {
        this.samplesWithNoEnd = samplesWithNoEnd;
        this.wholeRunHasOneWithNoEnd = wholeRunHasOneWithNoEnd;
    }

    public long getTotalSamples() {
        return totalSamples;
    }

    public void setTotalSamples(long totalSamples) {
        this.totalSamples = totalSamples;
    }

    public long getTotalErrors() {
        return totalErrors;
    }

    public void setTotalErrors(long totalErrors) {
        this.totalErrors = totalErrors;
    }

    public String getToolName() {
        return toolName;
    }

    public void setToolName(String toolName) {
        this.toolName = toolName;
    }

    public String getToolVersion() {
        return toolVersion;
    }

    public void setToolVersion(String toolVersion) {
        this.toolVersion = toolVersion;
    }

    public java.util.List<String> getNotMeasured() {
        return notMeasured;
    }

    public void setNotMeasured(java.util.List<String> notMeasured) {
        this.notMeasured = notMeasured;
    }

    public String getTimeResolution() {
        return timeResolution;
    }

    public void setTimeResolution(String timeResolution) {
        this.timeResolution = timeResolution;
    }

    public String getJmeterVersion() {
        return jmeterVersion;
    }

    public void setJmeterVersion(String jmeterVersion) {
        this.jmeterVersion = jmeterVersion;
    }

    public String getReportGeneratedAt() {
        return reportGeneratedAt;
    }

    public void setReportGeneratedAt(String reportGeneratedAt) {
        this.reportGeneratedAt = reportGeneratedAt;
    }

    /**
     * The same moment as {@link #getReportGeneratedAt()}, as an ISO-8601 instant
     * ("2026-10-03T13:10:16.123Z"). The formatted string is in the generating JVM's zone and is the
     * CI/CD JSON's {@code generatedAt}, so it stays as it is; the page reads this one to write the
     * header in the reader's zone (SF38). Not part of the run's identity, and not in the JSON.
     */
    public String getReportGeneratedAtIso() {
        return reportGeneratedAtIso;
    }

    public void setReportGeneratedAtIso(String reportGeneratedAtIso) {
        this.reportGeneratedAtIso = reportGeneratedAtIso;
    }

    public long getRampUpDurationMillis() {
        return rampUpDurationMillis;
    }

    public void setRampUpDurationMillis(long rampUpDurationMillis) {
        this.rampUpDurationMillis = rampUpDurationMillis;
    }
}
