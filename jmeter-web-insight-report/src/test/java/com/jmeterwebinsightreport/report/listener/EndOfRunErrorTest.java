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

import static org.junit.jupiter.api.Assertions.*;

/**
 * A run whose report cannot be built ends as the docs promise (FEATURES.md, Exit Codes and Console Markers), whatever
 * went wrong: an Error - no memory left, a class that is missing - as much as an exception. Each case is a JVM of its
 * own with JMeter's own engine in it ({@link EndOfRunErrorMain}), because what is judged is its exit code.
 */
class EndOfRunErrorTest {

    private static final String FAILED = "WEB-INSIGHT-REPORT: FAILED ";
    private static final String EXITING = "WEB-INSIGHT-REPORT: exiting 1 because webinsight.report.failonerror=true";
    private static final String EXITING_ON_ASSERT =
            "WEB-INSIGHT-REPORT: exiting 1 because webinsight.report.failonassert=true";
    private static final String VERDICT = "Asserts: FAIL - 1 declared, 1 failed";

    @TempDir
    Path dir;

    private int exit;

    /** Runs the small test and returns every line it printed, on both channels. */
    private List<String> run(String heap, String... arguments) throws Exception {
        Path report = Files.createDirectories(dir.resolve("report"));
        List<String> command = new ArrayList<>(Arrays.asList(
                new File(System.getProperty("java.home"), "bin/java").getPath(), "-Xmx" + heap,
                "-XX:-HeapDumpOnOutOfMemoryError", EndOfRunErrorMain.class.getName(), report.toString()));
        command.addAll(Arrays.asList(arguments));
        ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true);
        File said = dir.resolve("said.txt").toFile();
        builder.redirectOutput(said);
        builder.environment().put("CLASSPATH", System.getProperty("surefire.test.class.path",
                System.getProperty("java.class.path")));
        Process process = builder.start();
        if (!process.waitFor(120, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            fail("the run did not end: " + Files.readString(said.toPath()));
        }
        exit = process.exitValue();
        try (java.util.stream.Stream<Path> files = Files.list(report)) {
            assertEquals(0, files.filter(p -> p.toString().endsWith(".html")).count(), "a report after all");
        }
        return Files.readAllLines(said.toPath(), StandardCharsets.UTF_8);
    }

    /** The same run with one assert it breaches, a build that stops on a FAIL, and no exit for the report's own failure. */
    private List<String> judgedRun(String heap, String what, String... more) throws Exception {
        Path annotations = Files.writeString(dir.resolve("annotations.json"), "{\"assertions\": [{\"id\": \"breached\","
                + " \"target\": {\"scope\": \"overall\"}, \"metric\": \"errorRate\", \"fail\": {\"lt\": 50}}]}");
        List<String> arguments = new ArrayList<>(Arrays.asList(what, "webinsight.report.annotations=" + annotations,
                "webinsight.report.failonerror=false", "webinsight.report.failonassert=true"));
        arguments.addAll(Arrays.asList(more));
        return run(heap, arguments.toArray(new String[0]));
    }

    private void theVerdictStands(List<String> said) {
        assertEquals(1, count(said, VERDICT), "the verdict, once: " + said);
        assertEquals(1, count(said, FAILED), "and what became of the report: " + said);
        assertTrue(said.contains(EndOfRunErrorMain.LATER_LISTENER), "the listeners after it ended too: " + said);
        assertEquals(1, count(said, EXITING_ON_ASSERT), "the exit names the flag that asked for it: " + said);
        assertEquals(1, exit, "an assert said FAIL and the build went on: " + said);
    }

    private static long count(List<String> said, String start) {
        return said.stream().filter(line -> line.startsWith(start)).count();
    }

    @Test
    void aMissingClassAtTheReportEndsAsAFailedRunThatSaysSo() throws Exception {
        List<String> said = run("256m", "missing-class");

        assertEquals(1, count(said, FAILED), "one line for the pipeline to grep: " + said);
        assertTrue(said.stream().anyMatch(line -> line.contains("java.lang.NoClassDefFoundError")),
                "the class of what was thrown is named: " + said);
        assertTrue(said.contains(EndOfRunErrorMain.LATER_LISTENER), "the listeners after it ended too: " + said);
        assertEquals(1, count(said, EXITING), "the exit is explained once: " + said);
        assertEquals(1, exit, "no report was written, and the run says it succeeded: " + said);
    }

    @Test
    void failonerrorFalseBuysBackTheExitCodeAndNothingElse() throws Exception {
        List<String> said = run("256m", "missing-class", "webinsight.report.failonerror=false");

        assertEquals(1, count(said, FAILED), "said all the same: " + said);
        assertTrue(said.contains(EndOfRunErrorMain.LATER_LISTENER), said.toString());
        assertEquals(0, count(said, "WEB-INSIGHT-REPORT: exiting"), said.toString());
        assertEquals(0, exit, said.toString());
    }

    /** Chart data that cannot be put in place publishes nothing: the run was judged all the same. */
    @Test
    void aFailStillFailsTheBuildWhenTheReportCannotBePublished() throws Exception {
        Files.createDirectories(dir.resolve("report/web-insight-data.js/keep"));
        theVerdictStands(judgedRun("256m", "nothing", "webinsight.report.externaldata=true"));
    }

    @Test
    void aFailStillFailsTheBuildWhenThePageCannotBeBuilt() throws Exception {
        theVerdictStands(judgedRun("256m", "missing-class-after-the-verdict"));
    }

    @Test
    void aFailStillFailsTheBuildWhenThePageRunsOutOfMemory() throws Exception {
        theVerdictStands(judgedRun("64m", "out-of-memory-after-the-verdict"));
    }

    /** What the run was told to be stopped by beside its verdict: a server check that never ran. */
    @Test
    void aServerCheckThatNeverRanStillFailsTheBuildThatAskedForIt() throws Exception {
        Files.createDirectories(dir.resolve("report/web-insight-data.js/keep"));
        Path annotations = Files.writeString(dir.resolve("server.json"), "{\"serverMetrics\": {\"components\": {\"db\":"
                + " {\"type\": \"postgres\"}}, \"asserts\": [{\"id\": \"typo\", \"component\": \"db\","
                + " \"metric\": \"no-such-metric\", \"fail\": {\"gt\": 0}}]}}");
        List<String> said = run("256m", "nothing", "webinsight.report.externaldata=true",
                "webinsight.report.annotations=" + annotations, "webinsight.report.failonerror=false",
                "webinsight.report.server.failonerror=true");

        assertEquals(1, count(said, "WEB-INSIGHT-REPORT: CONFIG ERROR - "), said.toString());
        assertEquals(1, count(said, FAILED), said.toString());
        assertEquals(1, exit, said.toString());
    }

    /** An error before the run is judged leaves no verdict to honour: failonerror=false decides alone, as before. */
    @Test
    void anErrorBeforeTheVerdictLeavesNoneToHonour() throws Exception {
        List<String> said = judgedRun("256m", "missing-class");

        assertEquals(0, count(said, "Asserts: "), said.toString());
        assertEquals(1, count(said, FAILED), said.toString());
        assertEquals(0, exit, said.toString());
    }

    @Test
    void aReportThatRunsOutOfMemorySaysSoWithTheHeapFull() throws Exception {
        List<String> said = run("64m", "out-of-memory");

        assertEquals(1, count(said, FAILED), "one line for the pipeline to grep: " + said);
        assertTrue(said.stream().anyMatch(line -> line.startsWith(FAILED) && line.contains("out of memory")
                && line.contains("heap")), "what happened and what helps, in words: " + said);
        assertTrue(said.stream().anyMatch(line -> line.contains("java.lang.OutOfMemoryError")), said.toString());
        assertTrue(said.contains(EndOfRunErrorMain.LATER_LISTENER), "the listeners after it ended too: " + said);
        assertEquals(1, exit, "no report was written, and the run says it succeeded: " + said);
    }

    /** Nothing can be let go, so the exit and the line live on what was set aside before the report was built. */
    @Test
    void aHeapThatStaysFullStillFailsTheRunAndSaysSo() throws Exception {
        List<String> said = run("64m", "out-of-memory-for-good");

        assertEquals(1, exit, "no report was written, and the run says it succeeded: " + said);
        assertEquals(1, count(said, FAILED), "one line for the pipeline to grep: " + said);
    }

    @Test
    void aFailStillFailsTheBuildWhenTheHeapStaysFull() throws Exception {
        List<String> said = judgedRun("64m", "out-of-memory-after-the-verdict-for-good");

        assertEquals(1, exit, "an assert said FAIL and the build went on: " + said);
    }

    @Test
    void failonerrorFalseHoldsWithAFullHeapToo() throws Exception {
        List<String> said = run("64m", "out-of-memory-for-good", "webinsight.report.failonerror=false");

        assertEquals(0, exit, "the tester asked for no exit code: " + said);
    }
}
