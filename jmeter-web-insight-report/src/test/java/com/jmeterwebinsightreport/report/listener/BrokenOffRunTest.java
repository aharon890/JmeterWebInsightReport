package com.jmeterwebinsightreport.report.listener;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * F-715: a test that JMeter breaks off without telling its listeners ends as any run without a report (FEATURES.md, Exit Codes and
 * Console Markers). Each case is a JVM of its own with JMeter's own engine in it ({@link BrokenOffRunMain}).
 */
class BrokenOffRunTest {

    private static final String FAILED = "WEB-INSIGHT-REPORT: FAILED JMeter broke this test off";
    private static final String EXITING = "WEB-INSIGHT-REPORT: exiting 1 because webinsight.report.failonerror=true";

    @TempDir
    Path dir;

    private int exit;

    private List<String> run(String... arguments) throws Exception {
        List<String> command = new ArrayList<>(Arrays.asList(
                new File(System.getProperty("java.home"), "bin/java").getPath(), "-Xmx256m",
                BrokenOffRunMain.class.getName(), dir.resolve("report").toString()));
        command.addAll(Arrays.asList(arguments));
        File said = dir.resolve("said.txt").toFile();
        ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(said);
        builder.environment().put("CLASSPATH", System.getProperty("surefire.test.class.path",
                System.getProperty("java.class.path")));
        Process process = builder.start();
        if (!process.waitFor(60, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            fail("the run did not end: " + Files.readString(said.toPath()));
        }
        exit = process.exitValue();
        return Files.readAllLines(said.toPath(), StandardCharsets.UTF_8);
    }

    private boolean reportWritten() {
        return Files.exists(dir.resolve("report/web-insight-report.html"));
    }

    private static long count(List<String> said, String start) {
        return said.stream().filter(line -> line.startsWith(start)).count();
    }

    @Test
    void aGroupJMeterCannotStartFailsTheRun() throws Exception {
        List<String> said = run("refused-group");

        assertEquals(1, count(said, FAILED), "one line for the pipeline to grep: " + said);
        assertEquals(1, count(said, EXITING), "the exit is explained once: " + said);
        assertEquals(1, exit, "no report was written, and the run says it succeeded: " + said);
        assertTrue(said.contains(BrokenOffRunMain.SAMPLE_ENDED), "the group that runs is not cut off: " + said);
        assertTrue(said.contains(BrokenOffRunMain.HOOK_ENDED), "nor is the hook that saves the results file: " + said);
    }

    /** That listener comes before this one in the plan, so this one's testStarted never came either. */
    @Test
    void aListenerThatFailsAtTheStartFailsTheRun() throws Exception {
        List<String> said = run("failing-listener");

        assertEquals(1, count(said, FAILED), said.toString());
        assertEquals(1, count(said, EXITING), said.toString());
        assertEquals(1, exit, said.toString());
    }

    @Test
    void failonerrorFalseBuysBackTheExitCodeAndNothingElse() throws Exception {
        List<String> said = run("refused-group", "webinsight.report.failonerror=false");

        assertEquals(1, count(said, FAILED), "said all the same: " + said);
        assertEquals(0, count(said, "WEB-INSIGHT-REPORT: exiting"), said.toString());
        assertEquals(0, exit, said.toString());
    }

    @Test
    void aTestThatEndsIsNotTakenForOne() throws Exception {
        List<String> said = run("to-its-end");

        assertTrue(reportWritten(), said.toString());
        assertEquals(0, count(said, "WEB-INSIGHT-REPORT: FAILED"), said.toString());
        assertEquals(0, exit, said.toString());
    }

    /** Its end came, and no engine runs it anew: waited for again, a good run was called FAILED. */
    @Test
    void aListenerTurnedOnByAnotherThreadIsNotWaitedFor() throws Exception {
        List<String> said = run("turned-on-by-another-thread");

        assertTrue(reportWritten(), said.toString());
        assertEquals(0, count(said, "WEB-INSIGHT-REPORT: FAILED"), said.toString());
        assertEquals(0, exit, said.toString());
    }

    /** As Ctrl+C or JMeter's own "could not stop test": the JVM is told to end while the test runs. */
    @Test
    void anExitWhileTheTestRunsKeepsItsCode() throws Exception {
        List<String> said = run("exits-7");

        assertEquals(0, count(said, "WEB-INSIGHT-REPORT: FAILED"), said.toString());
        assertEquals(7, exit, said.toString());
    }
}
