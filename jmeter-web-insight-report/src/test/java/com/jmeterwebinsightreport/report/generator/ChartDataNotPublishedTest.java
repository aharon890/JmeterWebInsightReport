package com.jmeterwebinsightreport.report.generator;

import com.jmeterwebinsightreport.core.model.ReportData;
import com.jmeterwebinsightreport.core.rundata.RunSample;
import com.jmeterwebinsightreport.core.rundata.SampleFeed;
import com.jmeterwebinsightreport.core.rundata.RunDataRecorder;
import com.jmeterwebinsightreport.core.rundata.RunHeader;
import com.jmeterwebinsightreport.core.stats.LiveStatisticsEngine;
import com.jmeterwebinsightreport.report.exporter.ReportRebuild;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * A large report is a page and a chart-data file, and a page without its data is no report: when the chart data
 * cannot be put in place, nothing of the new run is published and the earlier report in the folder stays whole.
 * It used to publish the new page and its summary anyway - a page with no charts, or one beside the earlier run's
 * data.
 */
class ChartDataNotPublishedTest {

    @TempDir
    Path dir;

    private static ReportData run(String title, long start) {
        LiveStatisticsEngine engine = new LiveStatisticsEngine();
        for (int i = 0; i < 5; i++) {
            RunSample s = new RunSample("GET /a", start + i * 1000L, 100 + i, true);
            s.topLevel = true;
            SampleFeed.feed(engine, s, null);
        }
        return engine.buildReportData(title);
    }

    private ReportConfiguration config(String title) {
        ReportConfiguration config = new ReportConfiguration();
        config.setOutputDirectory(dir.toFile());
        config.setReportTitle(title);
        config.setExternalDataMode(true);
        config.setGenerateJunitXml(true);
        WebInsightReportGenerator.beginTestRun();
        return config;
    }

    private ReportArtifacts generate(String title, long start) throws IOException {
        return new WebInsightReportGenerator(config(title)).generateReport(run(title, start));
    }

    /** Every file of the folder but the lock, by name, with its content. */
    private Map<String, String> files() throws IOException {
        Map<String, String> found = new LinkedHashMap<>();
        List<Path> paths = new ArrayList<>();
        try (Stream<Path> all = Files.list(dir)) {
            all.filter(Files::isRegularFile).sorted().forEach(paths::add);
        }
        for (Path p : paths) {
            if (!p.getFileName().toString().equals(".web-insight-publish.lock")) {
                found.put(p.getFileName().toString(), Files.readString(p));
            }
        }
        return found;
    }

    @Test
    void chartDataThatCannotBePutInPlaceLeavesTheEarlierReportWhole() throws IOException {
        generate("EARLIER", 1_700_000_000_000L);
        Path data = dir.resolve("web-insight-data.js");
        Map<String, String> earlier = files();
        assertEquals(4, earlier.size(), "the page, its chart data, the summary and the JUnit file: " + earlier.keySet());

        // A folder that is not empty sits at the data file's name, so the rename onto it fails on every platform.
        Files.delete(data);
        Files.createDirectory(data);
        Files.createFile(data.resolve("keep"));
        earlier.remove("web-insight-data.js");

        IOException said = assertThrows(IOException.class, () -> generate("NEW", 1_700_000_900_000L),
                "the new run reported a page without its chart data as a report");

        assertEquals(earlier, files(), "the earlier report's files, byte for byte, and nothing of the new run");
        assertTrue(said.getMessage().contains(data.toString()), "names the file: " + said.getMessage());
        assertTrue(said.getMessage().contains("nothing of this run was published"), said.getMessage());
        String line = ReportArtifacts.failureLine(said);
        assertTrue(line.startsWith("WEB-INSIGHT-REPORT: FAILED "), line);
    }

    /** The other way round: the chart data could be replaced and the page cannot. */
    @Test
    void aPageThatCannotBePutInPlaceLeavesTheEarlierChartData() throws IOException {
        generate("EARLIER", 1_700_000_000_000L);
        Path html = dir.resolve("web-insight-report.html");
        Map<String, String> earlier = files();
        Files.delete(html);
        Files.createDirectory(html);
        Files.createFile(html.resolve("keep"));
        earlier.remove("web-insight-report.html");

        IOException said = assertThrows(IOException.class, () -> generate("NEW", 1_700_000_900_000L));

        assertEquals(earlier, files(), "the earlier report's files, byte for byte, and nothing of the new run");
        assertTrue(said.getMessage().contains(html.toString()), "names the file: " + said.getMessage());
        assertTrue(said.getMessage().contains("nothing of this run was published"), said.getMessage());
    }

    /** Windows replaces no file that is read-only; elsewhere the folder's own permission decides. */
    @Test
    @EnabledOnOs(OS.WINDOWS)
    void aReadOnlyPageLeavesTheWholeEarlierReport() throws IOException {
        generate("EARLIER", 1_700_000_000_000L);
        Map<String, String> earlier = files();
        File html = dir.resolve("web-insight-report.html").toFile();
        assertTrue(html.setReadOnly());
        try {
            assertThrows(IOException.class, () -> generate("NEW", 1_700_000_900_000L));
            assertEquals(earlier, files());
        } finally {
            assertTrue(html.setWritable(true));
        }
    }

    /** jmeter -g, build-report and the panel's Rebuild fail on the exception; what the run was judged is said first. */
    @Test
    void theVerdictOfARunThatPublishedNothingIsSaid() throws Exception {
        Files.createDirectory(dir.resolve("web-insight-data.js"));
        Files.createFile(dir.resolve("web-insight-data.js").resolve("keep"));
        ReportConfiguration config = config("NEW");
        config.setAnnotationsFile(Files.writeString(dir.resolve("asserts.json"), "{\"assertions\": [{\"id\": \"breached\","
                + " \"target\": {\"scope\": \"overall\"}, \"metric\": \"errorRate\", \"fail\": {\"lt\": 50}}]}").toFile());
        ByteArrayOutputStream said = new ByteArrayOutputStream();

        assertThrows(IOException.class, () -> ReportRebuild.generateAndAnnounce(config,
                run("NEW", 1_700_000_900_000L), null, new PrintStream(said, true), null));

        assertEquals("Asserts: FAIL - 1 declared, 1 failed", said.toString().trim());
    }

    /** The run data is recorded in the temporary folder, with every response body in it: it must not stay there. */
    @Test
    void theRunDataOfARunThatPublishedNothingIsDropped() throws Exception {
        Files.createDirectory(dir.resolve("web-insight-data.js"));
        Files.createFile(dir.resolve("web-insight-data.js").resolve("keep"));
        ReportConfiguration config = config("NEW");
        RunDataRecorder recorder = RunDataRecorder.open(new RunHeader(RunHeader.TOOL_JMETER, "5.6.3", "NEW"), 1000);
        Field staging = RunDataRecorder.class.getDeclaredField("staging");
        staging.setAccessible(true);
        File recorded = (File) staging.get(recorder);
        assertTrue(recorded.isFile(), "recorded so far in " + recorded);
        config.setRunDataRecorder(recorder);

        assertThrows(IOException.class, () -> ReportRebuild.generateAndAnnounce(config,
                run("NEW", 1_700_000_900_000L), null, new PrintStream(OutputStream.nullOutputStream()), null));

        assertFalse(recorded.exists(), "still there: " + recorded);
        assertEquals(Map.of(), files());
    }

    @Test
    void aSummaryThatCannotBeWrittenStillLeavesTheReport() throws IOException {
        // The rule that stays: a report without its CI/CD summary is worth having.
        Path json = Files.createDirectory(dir.resolve("web-insight-report.json"));
        Files.createFile(json.resolve("keep"));

        ReportArtifacts artifacts = generate("NEW", 1_700_000_900_000L);

        assertEquals(ReportArtifacts.Outcome.WRITTEN, artifacts.outcome(ReportArtifacts.Kind.HTML));
        assertEquals(ReportArtifacts.Outcome.WRITTEN, artifacts.outcome(ReportArtifacts.Kind.DATA));
        assertEquals(ReportArtifacts.Outcome.FAILED, artifacts.outcome(ReportArtifacts.Kind.JSON));
        assertTrue(Files.isRegularFile(dir.resolve("web-insight-report.html")));
        assertTrue(Files.isRegularFile(dir.resolve("web-insight-data.js")));
    }
}
