package com.jmeterwebinsightreport.report.exporter;

import com.jmeterwebinsightreport.core.model.OverallMetrics;
import com.jmeterwebinsightreport.core.model.ReportData;
import com.jmeterwebinsightreport.report.generator.ReportConfiguration;
import org.apache.jmeter.util.JMeterUtils;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code jmeter -g} and the Rebuild button read a results file by the save settings of the JMeter they run in, as JMeter's own
 * HTML report does. These hold the way from JMeter's settings to the parser; {@code ResultsFileFormatTest} holds the reading, and
 * run-error-tests.sh N11, N12 and N15 both, with a real JMeter whose settings differ from its defaults.
 */
class ResultsFilesAsSavedTest {

    private static final File PLAIN = new File("../test-plans/goldens/plain.jtl");

    @TempDir
    Path work;

    @BeforeAll
    static void initJMeterProperties() throws IOException {
        if (JMeterUtils.getJMeterProperties() == null) {
            File empty = File.createTempFile("wir-test-", ".properties");
            empty.deleteOnExit();
            JMeterUtils.loadJMeterProperties(empty.getAbsolutePath());
        }
    }

    private static ReportData parsed(File file) throws IOException {
        ReportConfiguration config = new ReportConfiguration();
        config.setProperties(name -> null);
        return ReportRebuild.parse(file, config, name -> null);
    }

    private static String told(ReportData data) {
        OverallMetrics run = OverallMetrics.of(data);
        return run.getTotalSamples() + " samples, " + run.getTotalErrors() + " errors, " + run.getMean() + " ms: "
                + data.getSamplerStatistics().stream().map(s -> s.getSamplerName() + " " + s.getSampleCount()).sorted()
                        .collect(Collectors.joining(", "));
    }

    /** F-295: JMeter saves the rows alone with print_field_names=false, in the columns of its other save settings. */
    @Test
    void aFileWithNoHeaderRowIsReadByTheColumnsThisJMeterSaves() throws IOException {
        List<String> lines = Files.readAllLines(PLAIN.toPath());
        assertEquals("timeStamp,elapsed,label,responseCode,responseMessage,threadName,dataType,success,failureMessage,bytes,"
                + "sentBytes,grpThreads,allThreads,URL,Latency,IdleTime,Connect", lines.get(0), "JMeter's default columns");
        File rows = Files.write(work.resolve("rows.jtl"), lines.subList(1, lines.size())).toFile();

        assertEquals(told(parsed(PLAIN)), told(parsed(rows)));
    }

    /** F-293: read by its own header row, also where this JMeter saves with a comma; and so is a baseline. */
    @Test
    void aFileSavedWithAnotherDelimiterIsReadAndSoIsABaseline() throws IOException {
        List<String> lines = Files.readAllLines(PLAIN.toPath());
        assertTrue(lines.stream().noneMatch(line -> line.contains(";") || line.contains("\"")), "a plain exchange is exact");
        File semicolons = Files.write(work.resolve("semicolons.jtl"),
                lines.stream().map(line -> line.replace(',', ';')).collect(Collectors.toList())).toFile();
        assertEquals(told(parsed(PLAIN)), told(parsed(semicolons)));

        List<String> said = new ArrayList<>();
        Map<String, String> settings = Map.of("webinsight.report.filename", "report.html",
                "webinsight.report.baseline", semicolons.getPath());
        ReportConfiguration config = ReportRebuild.configuration(work.toFile(), settings::get, said::add);
        ReportRebuild.generateAndAnnounce(config, ReportRebuild.parse(PLAIN, config, settings::get), null, System.out, null);
        assertEquals(List.of(), said, "nothing is said of the baseline");
        assertTrue(Files.readString(work.resolve("report.html")).replace("\\\"", "\"").contains("\"hasComparison\":true"),
                "the page compares");
    }
}
