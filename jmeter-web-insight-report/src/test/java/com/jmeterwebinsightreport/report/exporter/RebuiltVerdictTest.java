package com.jmeterwebinsightreport.report.exporter;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The verdict and the exit code of a report rebuilt from a results file. JMeter saved this one without sub-results
 * ({@code jmeter.save.saveservice.subresults=false}): the transaction's three steps are not in it, and the requests after
 * it, half of the run's samples, failed. Read as the steps, they would turn the FAIL into a PASS.
 */
class RebuiltVerdictTest {

    @TempDir
    Path dir;

    @Test
    void failedSamplesAfterATransactionFailTheBuildWhenItsStepsWereNotSaved() throws Exception {
        StringBuilder rows = new StringBuilder("timeStamp,elapsed,label,responseCode,responseMessage,threadName,success,"
                + "bytes,grpThreads,allThreads,Latency,IdleTime,Connect\n");
        for (long at = 1_798_340_000_000L; at < 1_798_340_003_000L; at += 1000) {
            rows.append(at).append(",60,Buy,200,\"Number of samples in transaction : 3, number of failing samples : 0\"")
                    .append(",Users 1-1,true,300,1,1,0,0,0\n");
            rows.append(at + 60).append(",0,Prepare data,200,OK,Users 1-1,true,0,1,1,0,0,0\n");
            rows.append(at + 60).append(",40,Ship,500,Error,Users 1-1,false,100,1,1,0,0,0\n");
            rows.append(at + 100).append(",40,Receipt,500,Error,Users 1-1,false,100,1,1,0,0,0\n");
        }
        Path results = Files.writeString(dir.resolve("results.jtl"), rows);
        Path rules = Files.writeString(dir.resolve("rules.json"), "{\"assertions\": [{\"id\": \"errors\","
                + " \"target\": {\"scope\": \"overall\"}, \"metric\": \"errorRate\", \"fail\": {\"gt\": 20}}]}");
        File said = dir.resolve("said.txt").toFile();
        ProcessBuilder builder = new ProcessBuilder(new File(System.getProperty("java.home"), "bin/java").getPath(),
                "-Xmx256m", ExportMain.class.getName(), results.toString(),
                "jmeter.reportgenerator.outputdir=" + dir.resolve("report"),
                "webinsight.report.annotations=" + rules, "webinsight.report.failonassert=true")
                .redirectErrorStream(true).redirectOutput(said);
        builder.environment().put("CLASSPATH", System.getProperty("surefire.test.class.path",
                System.getProperty("java.class.path")));

        Process process = builder.start();
        if (!process.waitFor(120, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            fail("the export did not end: " + Files.readString(said.toPath()));
        }

        List<String> lines = Files.readAllLines(said.toPath(), StandardCharsets.UTF_8);
        assertTrue(lines.stream().anyMatch(line -> line.contains("Asserts: FAIL - 1 declared, 1 failed")), lines.toString());
        assertEquals(1, process.exitValue(), "6 of 12 samples failed, and the build went on: " + lines);
    }
}
