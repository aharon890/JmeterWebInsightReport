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
}
