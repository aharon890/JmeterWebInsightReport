package com.jmeterwebinsightreport.core.parser;

import com.jmeterwebinsightreport.core.model.ApdexThresholds;
import com.jmeterwebinsightreport.core.model.ErrorSummary;
import com.jmeterwebinsightreport.core.model.ReportData;
import com.jmeterwebinsightreport.core.rundata.RunSample;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Every column of a results file, wherever it stands, and what the reader says of the rows it could not read. JMeter
 * writes the columns in one order, so no other test had an optional column first: mutation testing
 * ({@code test-plans/scripts/mutation-test.mjs java --scope numbers}) found that a reader taking position 0 for "no such
 * column" passed them all.
 */
class JtlParserColumnsTest {

    private static final List<String> COLUMNS = Arrays.asList("timeStamp", "elapsed", "label", "responseCode", "responseMessage",
            "threadName", "success", "failureMessage", "bytes", "sentBytes", "grpThreads", "allThreads", "URL", "Latency",
            "IdleTime", "Connect", "SampleCount", "ErrorCount", "Hostname");
    private static final List<String> ROW = Arrays.asList("1700000000000", "250", "GET /a", "503", "Service Unavailable",
            "Users 1-7", "false", "expected 200", "4096", "321", "3", "5", "https://shop.example/a", "120",
            "40", "15", "6", "2", "load-1");

    @TempDir
    Path tempDir;

    private File write(String... lines) throws IOException {
        Path file = Files.createTempFile(tempDir, "run", ".jtl");
        Files.write(file, (String.join("\n", lines) + "\n").getBytes(StandardCharsets.UTF_8));
        return file.toFile();
    }

    private static List<RunSample> read(JtlParser parser, File file) throws IOException {
        List<RunSample> seen = new ArrayList<>();
        parser.setSampleTap(seen::add);
        parser.parse(file, "columns");
        return seen;
    }

    private static String without(List<String> cells, String... columns) {
        List<String> left = new ArrayList<>();
        for (int i = 0; i < COLUMNS.size(); i++) {
            if (!Arrays.asList(columns).contains(COLUMNS.get(i))) {
                left.add(cells.get(i));
            }
        }
        return String.join(",", left);
    }

    @Test
    void everyColumnIsReadWhereverItStandsTheFirstPlaceIncluded() throws IOException {
        for (int first = 0; first < COLUMNS.size(); first++) {
            List<String> header = new ArrayList<>(COLUMNS), row = new ArrayList<>(ROW);
            header.add(0, header.remove(first));
            row.add(0, row.remove(first));
            List<RunSample> seen = read(new JtlParser(), write(String.join(",", header), String.join(",", row)));
            assertEquals(1, seen.size());
            RunSample s = seen.get(0);
            String at = COLUMNS.get(first) + " first";
            assertEquals(1700000000000L, s.start, at);
            assertEquals(250L, s.elapsed, at);
            assertEquals(1700000000290L, s.end, at + ": start, 250 ms and 40 ms of pauses");
            assertEquals(40L, s.idle, at);
            assertEquals("GET /a", s.name, at);
            assertEquals("503", s.code, at);
            assertEquals("Service Unavailable", s.message, at);
            assertEquals("Users 1-7", s.user, at);
            assertEquals(false, s.success, at);
            assertEquals("expected 200", s.failureMessage, at);
            assertEquals(4096L, s.bytes, at);
            assertEquals(321L, s.sentBytes, at);
            assertEquals(5, s.threads, at + ": every thread of the run, not the group's 3");
            assertEquals("https://shop.example/a", s.url, at);
            assertEquals(120L, s.latency, at);
            assertEquals(15L, s.connect, at);
            assertEquals(6, s.samples, at);
            assertEquals(2L, s.errors, at);
            assertEquals("load-1", s.hostname, at);
            assertNull(s.engine, at + ": a computer may run several");
        }
    }

    @Test
    void theGroupsThreadsStandInWhereTheRunsAreNotWritten() throws IOException {
        RunSample s = read(new JtlParser(), write(without(COLUMNS, "allThreads"), without(ROW, "allThreads"))).get(0);
        assertEquals(3, s.threads);
        s = read(new JtlParser(), write(without(COLUMNS, "allThreads", "grpThreads"), without(ROW, "allThreads", "grpThreads"))).get(0);
        assertNull(s.threads, "none reported");
        List<String> none = new ArrayList<>(ROW);
        none.set(COLUMNS.indexOf("allThreads"), "0");
        assertNull(read(new JtlParser(), write(String.join(",", COLUMNS), String.join(",", none))).get(0).threads);
    }

    @Test
    void anErrorCountOfNoneIsKeptAndOneThatIsNotWrittenIsNotInvented() throws IOException {
        List<String> none = new ArrayList<>(ROW);
        none.set(COLUMNS.indexOf("ErrorCount"), "0");
        assertEquals(0L, read(new JtlParser(), write(String.join(",", COLUMNS), String.join(",", none))).get(0).errors);
        assertNull(read(new JtlParser(), write(without(COLUMNS, "ErrorCount"), without(ROW, "ErrorCount"))).get(0).errors);
    }

    @Test
    void aSampleIsHandedOnWithItsNumberAndTheTransactionItRanIn() throws IOException {
        String header = "timeStamp,elapsed,label,responseCode,responseMessage,threadName,success";
        String two = "Number of samples in transaction : 2, number of failing samples : 0";
        List<RunSample> seen = read(new JtlParser(), write(header,
                "1000,300,Buy,200,\"" + two + "\",U 1-1,true",
                "1000,100,GET /a,200,OK,U 1-1,true",
                "1100,200,GET /b,200,OK,U 1-1,true",
                "5000,50,GET /a,200,OK,U 1-2,true"));
        assertEquals(Arrays.asList("r1", "r2", "r3", "r4"), seen.stream().map(s -> s.id).collect(Collectors.toList()));
        assertEquals(Arrays.asList(null, "r1", "r1", null), seen.stream().map(s -> s.parent).collect(Collectors.toList()));
        assertEquals(Arrays.asList(true, false, false, true), seen.stream().map(s -> s.topLevel).collect(Collectors.toList()));
        assertEquals(RunSample.Kind.TRANSACTION, seen.get(0).kind);
        assertEquals(RunSample.Kind.REQUEST, seen.get(1).kind);
        assertTrue(seen.stream().allMatch(s -> s.link == RunSample.Link.TRANSACTION));
    }

    @Test
    void theRampUpAndTheApdexLimitsOfTheReportReachIt() throws IOException {
        JtlParser parser = new JtlParser();
        parser.setRampUpDurationMillis(12000);
        parser.setApdexThresholds(new ApdexThresholds(100, 400));
        ReportData data = parser.parse(write("timeStamp,elapsed,label,responseCode,success", "1000,100,a,200,true", "2000,101,a,200,true",
                "3000,400,a,200,true", "4000,401,a,200,true"), "t");
        assertEquals(12000, data.getMetadata().getRampUpDurationMillis());
        assertEquals(100, data.getApdexThreshold(), 0);
        assertEquals(400, data.getApdexToleratedThreshold(), 0);
        assertEquals(0.5, data.getSamplerStatistics().get(0).getApdexScore(), 0,
                "100 ms satisfies, 101 and 400 ms are tolerated, 401 ms counts nothing: (1 + 0.5 + 0.5 + 0) / 4");
    }

    @Test
    void whenNoRowCouldBeReadTheMessageCountsThemAndNamesTheFirstThree() throws IOException {
        String header = "timeStamp,elapsed,label,responseCode,success";
        File bad = write(header, "10:00,1,a,200,true", "", "10:01,1,a,200,true", "10:02,1,a,200,true", "10:03,1,a,200,true");
        String said = assertThrows(IOException.class, () -> new JtlParser().parse(bad, "t")).getMessage();
        assertTrue(said.contains("all 4 data rows failed to parse (row 2: unparseable; row 4: unparseable; row 5: unparseable)"), said);
        File stray = write(header, "10:00,1,a,200,true", "10:01,1,\"a,200,true", "10:02,1,a,200,true", "", "10:03,1,a,200,true");
        said = assertThrows(IOException.class, () -> new JtlParser().parse(stray, "t")).getMessage();
        assertTrue(said.contains("all 4 data rows failed to parse (row 2: unparseable; rows 3-6: unbalanced quote joined 4 lines; "
                + "recovered 0, skipped 3)"), said);
        assertTrue(assertThrows(IOException.class, () -> new JtlParser().parse(Files.createTempFile(tempDir, "none", ".jtl").toFile(), "t"))
                .getMessage().startsWith("Empty JTL file"));
    }

    @Test
    void theErrorsAreListedMostFrequentFirstEachAsAShareOfTheRequestsErrorsAndSamples() throws IOException {
        List<String> rows = new ArrayList<>();
        rows.add("timeStamp,elapsed,label,responseCode,responseMessage,threadName,success");
        rows.add("1000,900,Buy,,\"Number of samples in transaction : 10, number of failing samples : 4\",U 1-1,false");
        for (int i = 0; i < 10; i++) {
            String result = i == 0 ? "404,Not Found,U 1-1,false" : i < 4 ? "503,Service Unavailable,U 1-1,false" : "200,OK,U 1-1,true";
            rows.add((1000 + i * 90) + ",90,GET /a," + result);
        }
        ReportData data = new JtlParser().parse(write(rows.toArray(new String[0])), "t");
        List<ErrorSummary> requests = data.requestErrorSummaries();
        assertEquals(Arrays.asList("503/Service Unavailable", "404/Not Found"),
                requests.stream().map(ErrorSummary::getErrorType).collect(Collectors.toList()));
        assertEquals(Arrays.asList("Service Unavailable", "Not Found"),
                requests.stream().map(ErrorSummary::getResponseMessage).collect(Collectors.toList()));
        assertEquals(Arrays.asList(75.0, 25.0), requests.stream().map(ErrorSummary::getPercentageOfErrors).collect(Collectors.toList()));
        assertEquals(Arrays.asList(30.0, 10.0), requests.stream().map(ErrorSummary::getPercentageOfAllSamples).collect(Collectors.toList()));
        ErrorSummary transaction = data.getErrorSummaries().stream().filter(ErrorSummary::isTransactionRow).findFirst().get();
        assertEquals(100, transaction.getPercentageOfErrors(), 0, "of the transactions' errors");
        assertEquals(100, transaction.getPercentageOfAllSamples(), 0, "of the transactions");
    }
}
