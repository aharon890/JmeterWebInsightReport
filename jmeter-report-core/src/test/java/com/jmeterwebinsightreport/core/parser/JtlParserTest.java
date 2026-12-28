package com.jmeterwebinsightreport.core.parser;

import com.jmeterwebinsightreport.core.model.ReportData;
import com.jmeterwebinsightreport.core.model.SamplerStatistics;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class JtlParserTest {

    @TempDir
    Path tempDir;

    /** The column layout JMeter writes by default. */
    private static final String HEADER = "timeStamp,elapsed,label,responseCode,responseMessage,"
            + "threadName,dataType,success,failureMessage,bytes,sentBytes,grpThreads,allThreads,"
            + "URL,Latency,IdleTime,Connect";

    private File writeJtl(String name, String content) throws IOException {
        Path p = tempDir.resolve(name);
        Files.write(p, content.getBytes(StandardCharsets.UTF_8));
        return p.toFile();
    }

    private File getResourceFile(String name) {
        URL url = getClass().getClassLoader().getResource("jtl/" + name);
        assertNotNull(url, "Test fixture file not found: " + name);
        // toURI, not getFile: getFile keeps the URL's %20, so a checkout under a path with a space
        // (C:\Users\First Last\...) found no fixture at all.
        try {
            return new File(url.toURI());
        } catch (java.net.URISyntaxException e) {
            throw new IllegalStateException(e);
        }
    }

    private SamplerStatistics findSampler(ReportData data, String name) {
        return data.getSamplerStatistics().stream()
                .filter(s -> s.getSamplerName().equals(name))
                .findFirst()
                .orElse(null);
    }

    @Test
    void parseValidJtl_returnsCorrectSampleCount() throws IOException {
        JtlParser parser = new JtlParser();
        ReportData data = parser.parse(getResourceFile("valid-small.jtl"), "TestRun");

        int totalSamples = data.getSamplerStatistics().stream()
                .mapToInt(s -> (int) s.getSampleCount())
                .sum();
        assertEquals(50, totalSamples);
    }

    @Test
    void parseValidJtl_returnsCorrectSamplerNames() throws IOException {
        JtlParser parser = new JtlParser();
        ReportData data = parser.parse(getResourceFile("valid-small.jtl"), "TestRun");

        Set<String> names = data.getSamplerStatistics().stream()
                .map(SamplerStatistics::getSamplerName)
                .collect(Collectors.toSet());

        assertEquals(3, names.size());
        assertTrue(names.contains("GET /api/users"));
        assertTrue(names.contains("POST /api/orders"));
        assertTrue(names.contains("GET /api/products"));
    }

    @Test
    void parseValidJtl_calculatesCorrectErrorCount() throws IOException {
        JtlParser parser = new JtlParser();
        ReportData data = parser.parse(getResourceFile("valid-small.jtl"), "TestRun");

        long totalErrors = data.getSamplerStatistics().stream()
                .mapToLong(SamplerStatistics::getErrorCount)
                .sum();
        assertEquals(3, totalErrors);
    }

    @Test
    void parseValidJtl_calculatesCorrectErrorRate() throws IOException {
        JtlParser parser = new JtlParser();
        ReportData data = parser.parse(getResourceFile("valid-small.jtl"), "TestRun");

        // GET /api/users: 1 error out of 20 = 5%
        SamplerStatistics users = findSampler(data, "GET /api/users");
        assertNotNull(users);
        assertEquals(5.0, users.getErrorRate(), 0.01);

        // POST /api/orders: 2 errors out of 15 = 13.33%
        SamplerStatistics orders = findSampler(data, "POST /api/orders");
        assertNotNull(orders);
        assertEquals(13.33, orders.getErrorRate(), 0.01);

        // GET /api/products: 0 errors out of 15 = 0%
        SamplerStatistics products = findSampler(data, "GET /api/products");
        assertNotNull(products);
        assertEquals(0.0, products.getErrorRate(), 0.01);
    }

    @Test
    void parseValidJtl_capturesResponseTimes() throws IOException {
        JtlParser parser = new JtlParser();
        ReportData data = parser.parse(getResourceFile("valid-small.jtl"), "TestRun");

        // GET /api/products: values are 50,60,70,80,90,100,110,120,130,140,150,55,65,75,85
        // min=50, max=150, mean = sum/15 = 1380/15 = 92.0
        SamplerStatistics products = findSampler(data, "GET /api/products");
        assertNotNull(products);
        assertEquals(50.0, products.getMinResponseTime(), 0.01);
        assertEquals(150.0, products.getMaxResponseTime(), 0.01);
        assertEquals(92.0, products.getMeanResponseTime(), 0.01);
    }

    /**
     * X1, the -g -o path. A sampler whose every sample took 0 ms reported a max of 4.9E-324
     * (Double.MIN_VALUE, the smallest positive double), beside a min of 0. Compared exactly.
     */
    @Test
    void parse_allZeroSamplerHasMaxZero() throws IOException {
        File jtl = writeJtl("zero.jtl", HEADER + "\n"
                + "1700000000000,0,ZERO,200,OK,T 1-1,text,true,,100,50,1,1,null,0,0,0\n"
                + "1700000000100,0,ZERO,200,OK,T 1-1,text,true,,100,50,1,1,null,0,0,0\n"
                + "1700000000200,0,ZERO,200,OK,T 1-1,text,true,,100,50,1,1,null,0,0,0\n"
                + "1700000000300,25,REAL,200,OK,T 1-1,text,true,,100,50,1,1,null,20,0,1\n");
        ReportData data = new JtlParser().parse(jtl, "TestRun");

        SamplerStatistics zero = findSampler(data, "ZERO");
        assertNotNull(zero);
        assertEquals(0.0, zero.getMaxResponseTime(), "no sample took 4.9E-324 ms");
        assertEquals(0.0, zero.getMinResponseTime());
        assertEquals(25.0, findSampler(data, "REAL").getMaxResponseTime());
    }

    @Test
    void parseValidJtl_capturesBytesMetrics() throws IOException {
        JtlParser parser = new JtlParser();
        ReportData data = parser.parse(getResourceFile("valid-small.jtl"), "TestRun");

        // GET /api/users: 20 samples, each 500 bytes received, 100 bytes sent
        SamplerStatistics users = findSampler(data, "GET /api/users");
        assertNotNull(users);
        assertEquals(20 * 500.0, users.getTotalReceivedBytes(), 0.01);
        assertEquals(20 * 100.0, users.getTotalSentBytes(), 0.01);
    }

    @Test
    void parseValidJtl_capturesConnectAndLatency() throws IOException {
        JtlParser parser = new JtlParser();
        ReportData data = parser.parse(getResourceFile("valid-small.jtl"), "TestRun");

        // GET /api/users: all Connect=5, Latency=10
        SamplerStatistics users = findSampler(data, "GET /api/users");
        assertNotNull(users);
        assertEquals(5.0, users.getMeanConnectTime(), 0.01);
        assertEquals(10.0, users.getMeanLatency(), 0.01);

        // POST /api/orders: all Connect=10, Latency=20
        SamplerStatistics orders = findSampler(data, "POST /api/orders");
        assertNotNull(orders);
        assertEquals(10.0, orders.getMeanConnectTime(), 0.01);
        assertEquals(20.0, orders.getMeanLatency(), 0.01);
    }

    @Test
    void parseEmptyJtl_returnsEmptyReportData() throws IOException {
        JtlParser parser = new JtlParser();
        // header-only.jtl has only the header line and no data rows.
        // The parser creates a LiveStatisticsEngine and calls buildReportData even with 0 samples,
        // resulting in a ReportData with empty sampler statistics.
        ReportData data = parser.parse(getResourceFile("header-only.jtl"), "EmptyTest");
        assertNotNull(data);
        assertTrue(data.getSamplerStatistics().isEmpty());
        assertEquals(0, data.getMetadata().getTotalSamples());
    }

    @Test
    void parseMissingOptionalColumns_stillWorks() throws IOException {
        JtlParser parser = new JtlParser();
        ReportData data = parser.parse(getResourceFile("missing-optional-columns.jtl"), "MinimalTest");

        assertNotNull(data);
        int totalSamples = data.getSamplerStatistics().stream()
                .mapToInt(s -> (int) s.getSampleCount())
                .sum();
        assertEquals(10, totalSamples);
    }

    @Test
    void parseQuotedFields_handlesCorrectly() throws IOException {
        JtlParser parser = new JtlParser();
        ReportData data = parser.parse(getResourceFile("quoted-fields.jtl"), "QuotedTest");

        assertNotNull(data);
        Set<String> names = data.getSamplerStatistics().stream()
                .map(SamplerStatistics::getSamplerName)
                .collect(Collectors.toSet());

        // The file has 3 unique samplers with commas in the names:
        // "GET /api/search?q=hello,world", "POST /api/data,upload", "GET /api/report?fields=a,b,c"
        assertEquals(3, names.size());
        assertTrue(names.contains("GET /api/search?q=hello,world"));
        assertTrue(names.contains("POST /api/data,upload"));
        assertTrue(names.contains("GET /api/report?fields=a,b,c"));
    }

    @Test
    void parseMalformedRows_skipsAndContinues() throws IOException {
        JtlParser parser = new JtlParser();
        ReportData data = parser.parse(getResourceFile("malformed-rows.jtl"), "MalformedTest");

        assertNotNull(data);
        int totalSamples = data.getSamplerStatistics().stream()
                .mapToInt(s -> (int) s.getSampleCount())
                .sum();
        assertEquals(7, totalSamples);
    }

    @Test
    void parseSingleSampler_works() throws IOException {
        JtlParser parser = new JtlParser();
        ReportData data = parser.parse(getResourceFile("single-sampler.jtl"), "SingleTest");

        assertNotNull(data);
        assertEquals(1, data.getSamplerStatistics().size());

        SamplerStatistics stat = data.getSamplerStatistics().get(0);
        assertEquals("GET /api/health", stat.getSamplerName());
        assertEquals(100, stat.getSampleCount());
        assertEquals(0, stat.getErrorCount());
    }

    @Test
    void parseJtl_buildsTimeBuckets() throws IOException {
        JtlParser parser = new JtlParser();
        ReportData data = parser.parse(getResourceFile("valid-small.jtl"), "TestRun");

        assertNotNull(data.getTimeSeries());
        assertFalse(data.getTimeSeries().isEmpty());
        // The data spans from 1700000000000 to 1700000005000 (5 seconds),
        // so there should be multiple 1-second buckets
        assertTrue(data.getTimeSeries().size() >= 2);
    }

    @Test
    void parseTransactionControllers_noHierarchyFromNamesAlone() throws IOException {
        // Names never nest anything: the hierarchy comes from real sub-result relationships (the
        // listener) or from a Transaction Controller's own row (B5, the test below), never from name
        // prefixes, which falsely nested and hid REST-style samplers (audit finding B8). This file has
        // no transaction rows.
        JtlParser parser = new JtlParser();
        ReportData data = parser.parse(getResourceFile("transaction-controllers.jtl"), "TCTest");

        assertNotNull(data.getTransactionHierarchy());
        assertTrue(data.getTransactionHierarchy().isEmpty(),
                "JTL parsing must not infer transaction hierarchy from names");

        // Every sampler is treated as top-level; none is falsely marked as a controller or child.
        for (SamplerStatistics s : data.getSamplerStatistics()) {
            assertNull(s.getParentSamplerName(),
                    "sampler '" + s.getSamplerName() + "' should have no parent");
            assertFalse(s.isTransactionController(),
                    "sampler '" + s.getSamplerName() + "' should not be a transaction controller");
        }
    }

    // ---- RFC 4180 / robustness (CORE-7, SEC-5, CORE-16) ----

    private static String row(long ts, String label, String responseMessage) {
        return ts + ",100," + label + ",200," + responseMessage
                + ",Thread Group 1-1,text,true,,500,100,5,5,null,10,0,5";
    }

    @Test
    void parse_quotedFieldSpanningLines_doesNotInventPhantomSamplers() throws IOException {
        // JMeter writes multi-line assertion text and response messages routinely. Reading
        // line-by-line split one record into two, and the tail parsed as its own sample with
        // every column shifted.
        String jtl = HEADER + "\n"
                + row(1700000000000L, "GET /api/users", "\"Assertion failed:\nexpected 200\nbut was 500\"") + "\n"
                + row(1700000001000L, "POST /api/login", "OK") + "\n";
        File file = writeJtl("multiline.jtl", jtl);

        ReportData data = new JtlParser().parse(file, "Multiline");

        Set<String> names = data.getSamplerStatistics().stream()
                .map(SamplerStatistics::getSamplerName).collect(Collectors.toSet());
        assertEquals(Set.of("GET /api/users", "POST /api/login"), names,
                "the embedded newlines must not create a third, invented sampler");
        assertEquals(2, data.getMetadata().getTotalSamples());
    }

    /**
     * An engine failure is not a malformed row (CORE-3).
     *
     * <p>One try used to cover parsing AND feeding the engine, and its catch returned "could not
     * parse". So an engine that threw after {@code recordSample} — in {@code recordError}, say —
     * left the sample in the statistics, called the row unparseable, and, on a record joined from
     * several physical lines, handed each line back to the engine on its own: the same sample
     * recorded twice, and the run reported as if nothing had happened.
     */
    @Test
    void parse_anEngineFailureAfterRecordSample_propagatesAndIsNeverReFed() throws IOException {
        // responseMessage last, so the first physical line of the joined record still carries
        // every column and the fallback parses it as a record of its own.
        String jtl = "timeStamp,elapsed,label,responseCode,success,responseMessage\n"
                + "1700000000000,100,GET /ok,200,true,OK\n"
                + "1700000001000,100,GET /broken,500,false,\"Server error:\nstack trace\"\n";
        File file = writeJtl("engine-failure.jtl", jtl);
        java.util.concurrent.atomic.AtomicInteger recorded = new java.util.concurrent.atomic.AtomicInteger();
        com.jmeterwebinsightreport.core.stats.LiveStatisticsEngine failing =
                new com.jmeterwebinsightreport.core.stats.LiveStatisticsEngine() {
                    @Override
                    public void recordSample(String samplerName, long responseTime, boolean isSuccess,
                                             long bytesReceived, long bytesSent, long timestamp,
                                             long endTime, long connectTime, long latency,
                                             long samples, long errors, boolean topLevel,
                                             boolean inApdex) {
                        recorded.incrementAndGet();
                        super.recordSample(samplerName, responseTime, isSuccess, bytesReceived,
                                bytesSent, timestamp, endTime, connectTime, latency, samples, errors,
                                topLevel, inApdex);
                    }

                    // The overload every path's one feed calls (SampleFeed, spec 001): it says whether the
                    // failed result is a transaction's own
                    @Override
                    public void recordError(String samplerName, String responseCode,
                                            String responseMessage, String failureMessage,
                                            long timestamp, String threadName,
                                            String requestUrl, String requestHeaders,
                                            String responseBody, boolean topLevel, long failures,
                                            boolean transactionRow) {
                        throw new IllegalStateException("engine broke");
                    }
                };

        RuntimeException thrown = null;
        try {
            new JtlParser().parse(file, "EngineFailure", failing);
        } catch (RuntimeException e) {
            thrown = e;
        }
        assertEquals(2, recorded.get(), "each row reaches the engine once — the failing one was re-fed");
        assertNotNull(thrown, "an engine failure must not be swallowed as an unparseable row");
        assertTrue(String.valueOf(thrown.getMessage()).contains("engine broke"),
                "the failure says what broke: " + thrown.getMessage());
    }

    @Test
    void parse_escapedQuotesBecomeLiteralQuotes() throws IOException {
        // RFC 4180: "" inside a quoted field is one literal quote. Toggling on every quote
        // dropped them, so a label no longer matched its baseline counterpart.
        String jtl = HEADER + "\n"
                + row(1700000000000L, "\"say \"\"hi\"\"\"", "OK") + "\n";
        File file = writeJtl("escaped-quotes.jtl", jtl);

        ReportData data = new JtlParser().parse(file, "Quotes");

        assertEquals(1, data.getSamplerStatistics().size());
        assertEquals("say \"hi\"", data.getSamplerStatistics().get(0).getSamplerName());
    }

    @Test
    void parse_leadingByteOrderMarkIsIgnored() throws IOException {
        // A GUI-saved JTL starts with a BOM, which used to make the first header read
        // "﻿timeStamp" and fail with a misleading missing-column error.
        String bom = String.valueOf((char) 0xFEFF);  // explicit, so source encoding can't matter
        String jtl = bom + HEADER + "\n" + row(1700000000000L, "GET /api/users", "OK") + "\n";
        File file = writeJtl("bom.jtl", jtl);

        ReportData data = new JtlParser().parse(file, "BOM");

        assertEquals(1, data.getSamplerStatistics().size());
        assertEquals("GET /api/users", data.getSamplerStatistics().get(0).getSamplerName());
    }

    @Test
    void parse_xmlJtl_failsWithAnActionableMessage() throws IOException {
        String xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<testResults version=\"1.2\">\n"
                + "<httpSample t=\"100\" lb=\"GET /api\" s=\"true\"/>\n</testResults>\n";
        File file = writeJtl("results.xml.jtl", xml);

        IOException e = assertThrows(IOException.class, () -> new JtlParser().parse(file, "XML"));
        assertTrue(e.getMessage().contains("XML-format JTL is not supported"), e.getMessage());
        assertTrue(e.getMessage().contains("output_format=csv"), e.getMessage());
    }

    @Test
    void parse_nonEpochTimestamps_failLoudlyInsteadOfProducingABlankReport() throws IOException {
        // With jmeter.save.saveservice.timestamp_format=yyyy/MM/dd HH:mm:ss every row throws.
        // Each one used to be caught and logged at WARN, and parse() returned an empty
        // ReportData — a blank report that looks like a plugin bug.
        String jtl = HEADER + "\n"
                + "\"2026/07/25 00:00:01\",100,GET /api/users,200,OK,T1,text,true,,500,100,5,5,null,10,0,5\n"
                + "\"2026/07/25 00:00:02\",120,GET /api/users,200,OK,T1,text,true,,500,100,5,5,null,10,0,5\n";
        File file = writeJtl("non-epoch.jtl", jtl);

        IOException e = assertThrows(IOException.class,
                () -> new JtlParser().parse(file, "NonEpoch"));
        assertTrue(e.getMessage().contains("No usable samples"), e.getMessage());
        assertTrue(e.getMessage().contains("timestamp_format=ms"), e.getMessage());
    }

    @Test
    void parse_someBadRows_stillReturnsTheGoodOnes() throws IOException {
        String jtl = HEADER + "\n"
                + row(1700000000000L, "GET /api/users", "OK") + "\n"
                + "not,a,valid,row\n"
                + row(1700000001000L, "GET /api/users", "OK") + "\n";
        File file = writeJtl("partial.jtl", jtl);

        ReportData data = new JtlParser().parse(file, "Partial");

        assertEquals(2, data.getMetadata().getTotalSamples(),
                "a few malformed rows must not abort the whole parse");
    }

    @Test
    void parse_isReusableAcrossFilesWithDifferentColumnCounts() throws IOException {
        // Parsing state used to live on the instance, so a second file with a different
        // column count pre-sized its arrays from the first and dropped rows.
        File wide = writeJtl("wide.jtl", HEADER + "\n" + row(1700000000000L, "wide", "OK") + "\n");
        File narrow = writeJtl("narrow.jtl",
                "timeStamp,elapsed,label,responseCode,success\n"
                + "1700000000000,100,narrow,200,true\n"
                + "1700000001000,110,narrow,200,true\n");

        JtlParser parser = new JtlParser();
        ReportData first = parser.parse(wide, "Wide");
        ReportData second = parser.parse(narrow, "Narrow");

        assertEquals(1, first.getMetadata().getTotalSamples());
        assertEquals(2, second.getMetadata().getTotalSamples());
        assertEquals("narrow", second.getSamplerStatistics().get(0).getSamplerName());
    }

    @Test
    void parseCsvLine_rfc4180Cases() {
        assertArrayEquals(new String[]{"a", "b", "c"}, JtlParser.parseCsvLine("a,b,c", ','));
        assertArrayEquals(new String[]{"a,b", "c"}, JtlParser.parseCsvLine("\"a,b\",c", ','));
        assertArrayEquals(new String[]{"a\"b", "c"}, JtlParser.parseCsvLine("\"a\"\"b\",c", ','));
        assertArrayEquals(new String[]{"a\nb", "c"}, JtlParser.parseCsvLine("\"a\nb\",c", ','));
        assertArrayEquals(new String[]{"", "", ""}, JtlParser.parseCsvLine(",,", ','));
        assertArrayEquals(new String[]{"trailing", ""}, JtlParser.parseCsvLine("trailing,", ','));
    }

    @Test
    void parse_strayQuoteDoesNotSwallowTheFollowingValidRows() throws IOException {
        // One row carries a single unbalanced quote. Joining lines purely by quote parity
        // absorbs every following well-formed row until the next odd-quote line, so a stray
        // quote destroyed up to 999 samples while being counted as ONE skipped record.
        StringBuilder jtl = new StringBuilder(HEADER).append("\n");
        jtl.append(row(1700000000000L, "GET /before", "OK")).append("\n");
        jtl.append("1700000001000,100,GET /stray\",200,OK,T1,text,true,,500,100,5,5,null,10,0,5\n");
        for (int i = 0; i < 20; i++) {
            jtl.append(row(1700000002000L + i, "GET /after", "OK")).append("\n");
        }
        File file = writeJtl("stray-quote.jtl", jtl.toString());

        ReportData data = new JtlParser().parse(file, "StrayQuote");

        SamplerStatistics after = findSampler(data, "GET /after");
        assertNotNull(after, "rows following the stray quote must survive");
        assertEquals(20, after.getSampleCount(), "every following valid row must be recovered");
        assertNotNull(findSampler(data, "GET /before"));
    }

    /**
     * F-865: a JMeter that is killed leaves half a line, and the next run with the same results file goes on in it. Wherever
     * the line is cut, every whole row behind it is read, one with a message of several lines too, and each once.
     */
    @Test
    void parse_aRowCutByAKilledRunCostsNoOtherRow() throws IOException {
        String transaction = "\"Number of samples in transaction : 2, number of failing samples : 0\"";
        String cut = row(1700000001000L, "CUT", transaction);
        String glued = row(1700000060000L, "GLUED", transaction);
        String longMessage = "\"expected \"\"a, b\"\"\nbut was\n\"\"c\"\"\"";
        for (String next : new String[]{"OK", transaction, longMessage}) {
            for (int at = 1; at < cut.length(); at++) {
                StringBuilder jtl = new StringBuilder(HEADER).append("\n");
                jtl.append(row(1700000000000L, "GOOD", transaction)).append("\n");
                jtl.append(cut, 0, at).append(glued).append("\n");
                jtl.append(row(1700000061000L, "GOOD", next)).append("\n");
                for (int i = 0; i < 6; i++) {
                    jtl.append(row(1700000062000L + 3 * i, "GOOD", "OK")).append("\n");
                    jtl.append(row(1700000062001L + 3 * i, "GOOD", transaction)).append("\n");
                    jtl.append(row(1700000062002L + 3 * i, "GOOD", i % 2 == 0 ? longMessage : "OK")).append("\n");
                }
                String where = "cut at " + at + ", then " + next + ": " + cut.substring(0, at);

                ReportData data = new JtlParser().parse(writeJtl("killed.jtl", jtl.toString()), "Killed");

                long good = data.getSamplerStatistics().stream().filter(r -> r.getSamplerName().equals("GOOD"))
                        .mapToLong(SamplerStatistics::getSampleCount).sum();
                assertEquals(20, good, where);
                assertTrue(data.getSamplerStatistics().stream().mapToLong(SamplerStatistics::getSampleCount).sum() <= 21, where);
            }
        }
    }

    /** Two of them one behind the other, and one as the last line of the file. */
    @Test
    void parse_severalRowsCutInsideTheirQuotes() throws IOException {
        String half = "1700000001000,100,CUT,200,\"Number of samples in transaction : 1, number of ";
        StringBuilder jtl = new StringBuilder(HEADER).append("\n");
        jtl.append(row(1700000000000L, "GOOD", "OK")).append("\n");
        jtl.append(half).append(row(1700000060000L, "GLUED", "OK")).append("\n");
        jtl.append(half).append(row(1700000060000L, "GLUED", "OK")).append("\n");
        for (int i = 0; i < 1500; i++) {
            jtl.append(row(1700000062000L + i, "GOOD", i % 7 == 0 ? "\"a, b\"" : "OK")).append("\n");
        }
        jtl.append(half).append(row(1700000070000L, "GLUED", "OK")).append("\n");
        for (int i = 0; i < 10; i++) {
            jtl.append(row(1700000072000L + i, "GOOD", "OK")).append("\n");
        }
        jtl.append(half);

        ReportData data = new JtlParser().parse(writeJtl("killed-often.jtl", jtl.toString()), "Killed");

        assertEquals(1511, findSampler(data, "GOOD").getSampleCount());
        assertTrue(data.getMetadata().getTotalSamples() <= 1514, "and " + data.getMetadata().getTotalSamples() + " in all");
    }

    @Test
    void parse_genuineMultilineFieldIsStillOneRecord() throws IOException {
        // The recovery path must not break the case the line joining exists for.
        String jtl = HEADER + "\n"
                + row(1700000000000L, "GET /api/users", "\"line one\nline two\nline three\"") + "\n"
                + row(1700000001000L, "POST /api/login", "OK") + "\n";
        File file = writeJtl("multiline-ok.jtl", jtl);

        ReportData data = new JtlParser().parse(file, "Multiline");

        assertEquals(2, data.getMetadata().getTotalSamples());
        assertEquals(2, data.getSamplerStatistics().size());
    }

    @Test
    void endStampedRowsArePlacedAtTheirStart() throws IOException {
        // sampleresult.timestamp.start=false: each row's timeStamp is its END (B3). A: 1,000 ms ending at
        // ...001000 (started ...000000) and 500 ms ending at ...003000 (started ...002500).
        File jtl = writeJtl("end-stamped.jtl", HEADER + "\n"
                + "1700000001000,1000,A,200,OK,T 1-1,text,true,,100,10,1,1,http://x/a,900,0,5\n"
                + "1700000003000,500,A,200,OK,T 1-1,text,true,,100,10,1,1,http://x/a,400,0,5\n");

        JtlParser parser = new JtlParser();
        parser.setTimestampIsStart(false);
        ReportData data = parser.parse(jtl, "end-stamped");

        assertEquals(1700000000000L, data.getMetadata().getStartTime().toEpochMilli(), "the first start");
        assertEquals(3000, data.getMetadata().getDurationMillis(), "first start to last end, as JMeter reads the file");
        assertEquals(2 / 3.0, findSampler(data, "A").getThroughput(), 1e-9);
        assertEquals(1700000000000L, data.getTimeSeries().get(0).getTimestamp().toEpochMilli(), "bucketed by start");
    }

    @Test
    void aStartStampedTransactionEndsWhereTheListenerEndsIt() throws IOException {
        // R07's table check (plan v2, 2026-11-06): a start-stamped transaction with "include timers" off
        // ends at start + elapsed + idle, where the listener's SampleResult ends it (B7), but -g ended it at
        // start + elapsed, its pauses left out: E31's rebuilt "Whole session" was measured over 694 ms where
        // the run report and JMeter's Aggregate Report in the plan measure 698, and read 5.8/s against 5.7.
        File jtl = writeJtl("start-stamped-transaction.jtl", HEADER + "\n"
                + "1700000000000,100,TX,200," + tx(1, 0) + ",T 1-1,,true,,100,10,1,1,,0,1000,0\n"
                + "1700000000000,100,A,200,OK,T 1-1,text,true,,100,10,1,1,http://x/a,90,0,5\n"
                + "1700000005000,100,TX,200," + tx(1, 0) + ",T 1-1,,true,,100,10,1,1,,0,1000,0\n"
                + "1700000005000,100,A,200,OK,T 1-1,text,true,,100,10,1,1,http://x/a,90,0,5\n");

        ReportData data = new JtlParser().parse(jtl, "start-stamped-transaction");

        assertEquals(1700000000000L, data.getMetadata().getStartTime().toEpochMilli());
        assertEquals(6100, data.getMetadata().getDurationMillis(), "to the last transaction's real end, after its pause");
        assertEquals(2 / 6.1, findSampler(data, "TX").getThroughput(), 1e-9, "2 over first start .. last real end");
        assertEquals("TX", findSampler(data, "A").getParentSamplerName(), "still nested");
    }

    @Test
    void anEndStampedTransactionStartsWhereTheListenerStartsIt() throws IOException {
        // Review finding (2026-11-05): an end-stamped transaction with "include timers" off is stamped at
        // its real end, after its pauses (IdleTime 1,000 here). The listener starts it at getStartTime(),
        // stamp - elapsed - idle; -g started it at stamp - elapsed, 1 s late, so a rebuild that began with
        // one had another start, duration and runId than the run report (E31 end-stamped: 1 ms)
        File jtl = writeJtl("end-stamped-transaction.jtl", HEADER + "\n"
                + "1700000002000,100,TX,200," + tx(1, 0) + ",T 1-1,,true,,100,10,1,1,,0,1000,0\n"
                + "1700000002000,100,A,200,OK,T 1-1,text,true,,100,10,1,1,http://x/a,90,0,5\n");

        JtlParser parser = new JtlParser();
        parser.setTimestampIsStart(false);
        ReportData data = parser.parse(jtl, "end-stamped-transaction");

        assertEquals(1700000000900L, data.getMetadata().getStartTime().toEpochMilli(),
                "stamp - elapsed - idle, as the listener's getStartTime()");
        assertEquals(1100, data.getMetadata().getDurationMillis(), "to its real end, the stamp");
        assertEquals("TX", findSampler(data, "A").getParentSamplerName(), "still nested (4.2.24)");
    }

    @Test
    void startStampedRowsAreReadAsTheyAlwaysWere() throws IOException {
        File jtl = writeJtl("start-stamped.jtl", HEADER + "\n"
                + "1700000001000,1000,A,200,OK,T 1-1,text,true,,100,10,1,1,http://x/a,900,0,5\n"
                + "1700000003000,500,A,200,OK,T 1-1,text,true,,100,10,1,1,http://x/a,400,0,5\n");

        ReportData data = new JtlParser().parse(jtl, "start-stamped");

        assertEquals(1700000001000L, data.getMetadata().getStartTime().toEpochMilli());
        assertEquals(2500, data.getMetadata().getDurationMillis());
    }

    @Test
    void aRowWithASampleCountStandsForThatManySamples() throws IOException {
        // B6: jmeter.save.saveservice.sample_count=true writes SampleCount and ErrorCount. JMeter's
        // Aggregate Report opened on the file reads each row as a StatisticalSampleResult and counts
        // both.
        File jtl = writeJtl("sample-count.jtl", "timeStamp,elapsed,label,responseCode,responseMessage,threadName,"
                + "success,bytes,sentBytes,SampleCount,ErrorCount" + "\n"
                + "1700000000000,1000,S,500,x,T 1-1,false,5000,500,10,3" + "\n"
                + "1700000001000,40,S,200,OK,T 1-1,true,500,50,1,0" + "\n");

        ReportData data = new JtlParser().parse(jtl, "sample-count");

        SamplerStatistics s = findSampler(data, "S");
        assertEquals(11, s.getSampleCount());
        assertEquals(3, s.getErrorCount(), "the row's ErrorCount, as JMeter reads the file");
        assertEquals(100, s.getMaxResponseTime(), 0.0);
        assertEquals(1040 / 11.0, s.getMeanResponseTime(), 1e-9);
    }

    @Test
    void withFailureMessagesOffAFailedAssertionIsJMetersAssertionFailed() throws IOException {
        // jmeter.save.saveservice.assertion_results_failure_message=false: JMeter's HTML report types the
        // error "Assertion failed" whatever the file holds
        File jtl = writeJtl("assertions-off.jtl", HEADER + "\n"
                + "1700000000000,100,Search,200,OK,TG 1-1,text,false,Test failed: x,500,50,1,1,http://x/s,90,0,5\n");
        JtlParser parser = new JtlParser();
        parser.setFailureMessageTypesErrors(false);

        ReportData data = parser.parse(jtl, "assertions-off");

        assertEquals("Assertion failed", data.getErrorSummaries().get(0).getErrorType());
    }

    @Test
    void anEndStampedTransactionIsNestedFromItsRealStart() throws IOException {
        // sampleresult.timestamp.start=false: the stamp is the end. Checkout really ran 0..350 ms (Cart
        // 0..100, a 50 ms pause, Pay 150..350): elapsed 300, idle 50, stamped at 350. Read as stamp -
        // elapsed it started at 50, after Cart did, and nothing was nested.
        String tx2 = "\"Number of samples in transaction : 2, number of failing samples : 0\"";
        File jtl = writeJtl("end-stamped-tx.jtl", HEADER + "\n"
                + "1700000000350,300,Checkout,200," + tx2 + ",TG 1-1,,true,,600,60,1,1,,0,50,0\n"
                + "1700000000100,100,Cart,200,OK,TG 1-1,text,true,,300,30,1,1,http://x/cart,90,0,5\n"
                + "1700000000350,200,Pay,200,OK,TG 1-1,text,true,,300,30,1,1,http://x/pay,190,0,5\n");
        JtlParser parser = new JtlParser();
        parser.setTimestampIsStart(false);

        ReportData data = parser.parse(jtl, "end-stamped-tx");

        assertEquals(Map.of("Checkout", List.of("Cart", "Pay")), data.getTransactionHierarchy());
        assertEquals(1, data.getTopLevelSampleCount());
    }

    @Test
    void aFailedAssertionsMessageIsReadFromTheFailureMessageColumn() throws IOException {
        // E1: the column JMeter writes the first failed assertion's message into
        File jtl = writeJtl("assertions.jtl", HEADER + "\n"
                + "1700000000000,100,Search,200,OK,TG 1-1,text,false,Test failed: text expected to contain /order-id/,500,50,1,1,http://x/s,90,0,5\n"
                + "1700000000100,100,Search,200,OK,TG 1-1,text,false,,500,50,1,1,http://x/s,90,0,5\n");

        ReportData data = new JtlParser().parse(jtl, "assertions");

        assertEquals(2, data.getErrorSummaries().size());
        assertTrue(data.getErrorSummaries().stream()
                .anyMatch(s -> s.getErrorType().equals("Test failed: text expected to contain /order-id/")));
        assertTrue(data.getErrorSummaries().stream().anyMatch(s -> s.getErrorType().equals("Assertion failed")));
        assertEquals("Test failed: text expected to contain /order-id/", data.getErrorRecords().get(0).getFailureMessage());
    }

    @Test
    void aTransactionsParentSampleNestsTheRowsWrittenAfterItAsTheListenerDoes() throws IOException {
        // B5: P11's rebuilt report counted 450 samples (every row) where its run report counted 50
        // (the transactions, each with its requests inside). "Checkout" generated a parent sample: its
        // row first, its two children right after, on its thread. "Report" did not: its children came
        // first and its row after them, so the listener received all three and so does the file.
        String tx2 = "\"Number of samples in transaction : 2, number of failing samples : 1\"";
        File jtl = writeJtl("transactions.jtl", HEADER + "\n"
                + "1700000000000,300,Checkout,500," + tx2 + ",TG 1-1,,false,,900,90,1,2,,0,40,0\n"
                + "1700000000000,100,Cart,200,OK,TG 1-1,text,true,,400,40,1,2,http://x/cart,90,0,5\n"
                + "1700000000120,200,Pay,500,Internal Server Error,TG 1-1,text,false,,500,50,1,2,http://x/pay,190,0,5\n"
                + "1700000000000,50,Home,200,OK,TG 1-2,text,true,,100,10,1,2,http://x/,40,0,5\n"
                + "1700000001000,100,Export,200,OK,TG 1-2,text,true,,100,10,1,2,http://x/export,90,0,5\n"
                + "1700000001100,100,Download,200,OK,TG 1-2,text,true,,100,10,1,2,http://x/dl,90,0,5\n"
                + "1700000001000,200,Report,200," + tx2.replace("1", "0") + ",TG 1-2,,true,,200,20,1,2,,0,0,0\n"
                + "1700000001300,50,Home,200,OK,TG 1-2,text,true,,100,10,1,2,http://x/,40,0,5\n");

        ReportData data = new JtlParser().parse(jtl, "transactions");

        assertEquals(Map.of("Checkout", List.of("Cart", "Pay")), data.getTransactionHierarchy());
        assertTrue(findSampler(data, "Checkout").isTransactionController());
        assertEquals("Checkout", findSampler(data, "Pay").getParentSamplerName());
        assertNull(findSampler(data, "Export").getParentSamplerName(), "no parent sample, nothing nested");
        assertNull(findSampler(data, "Report").getParentSamplerName());
        assertEquals(6, data.getTopLevelSampleCount(), "Checkout, Home x2, Export, Download, Report");
        assertEquals(1, data.getTopLevelErrorCount(), "the failed transaction, once");
        assertEquals(8, data.getMetadata().getTotalSamples(), "every row is still recorded");
        // T5: every response but the two transaction rows, by its code, in the second it ended
        Map<String, Long> codes = new java.util.TreeMap<>();
        data.getTimeSeries().forEach(b -> b.getResponseCodes().forEach((c, n) -> codes.merge(c, n, Long::sum)));
        assertEquals(Map.of("200", 5L, "500", 1L), codes);
        // E3: the Errors tab's population leaves the two transaction rows out
        assertEquals(6, data.getRequestSampleCount());
        assertEquals(1, data.requestErrorSummaries().size());
        assertEquals("Pay", data.requestErrorSummaries().get(0).getSamplerName());
        assertTrue(data.getErrorSummaries().stream().anyMatch(s -> s.isTransactionRow()
                && s.getSamplerName().equals("Checkout")), "the asserts still see the failed transaction");
    }

    private static String tx(int n, int failing) {
        return "\"Number of samples in transaction : " + n + ", number of failing samples : " + failing + "\"";
    }

    @Test
    void aNameRunOnItsOwnAndInsideAnotherTransactionCountsItsOwnRunsInTheWholeRun() throws IOException {
        // tails-conversation-flows, 2026-11: "Open the conversation" ran inside "Whole session" in some
        // sessions and on its own in the rest, and failed only on its own. The whole run was counted per
        // name, so every "Open" left the totals once one was nested: 0 errors shown, 17 real. A listener
        // in the plan receives Whole, and Open when it runs alone: 2 samples here, 1 failed.
        File jtl = writeJtl("mixed.jtl", HEADER + "\n"
                + "1700000000000,30,Whole,200," + tx(1, 0) + ",TG 1-1,,true,,300,30,1,1,,0,0,0\n"
                + "1700000000000,30,Open,200," + tx(1, 0) + ",TG 1-1,,true,,300,30,1,1,,0,0,0\n"
                + "1700000000000,30,Get,200,OK,TG 1-1,text,true,,300,30,1,1,http://x/get,20,0,5\n"
                + "1700000001000,40,Open,404," + tx(1, 1) + ",TG 1-1,,false,,300,30,1,1,,0,0,0\n"
                + "1700000001000,40,Get,404,Not Found,TG 1-1,text,false,,300,30,1,1,http://x/get,30,0,5\n");

        ReportData data = new JtlParser().parse(jtl, "mixed");

        assertEquals(2, data.getTopLevelSampleCount(), "Whole, and Open when it ran on its own");
        assertEquals(1, data.getTopLevelErrorCount(), "Open's own failure");
        assertEquals(2, findSampler(data, "Open").getSampleCount(), "its row counts every run of the name");
        assertNull(findSampler(data, "Open").getParentSamplerName(), "it ran on its own: a top-level row");
        assertTrue(findSampler(data, "Whole").isTransactionController());
        assertEquals(Map.of("Whole", List.of(), "Open", List.of("Get")), data.getTransactionHierarchy());
    }

    @Test
    void aTransactionAndItsOwnRequestOfTheSameNameCountOnceInTheWholeRun() throws IOException {
        // S1: the request inside "Login" is also called "Login". A listener in the plan receives the two
        // transactions; the requests are inside them
        File jtl = writeJtl("same-name.jtl", HEADER + "\n"
                + "1700000000000,30,Login,200," + tx(1, 0) + ",TG 1-1,,true,,300,30,1,1,,0,0,0\n"
                + "1700000000000,30,Login,200,OK,TG 1-1,text,true,,300,30,1,1,http://x/login,20,0,5\n"
                + "1700000001000,40,Login,500," + tx(1, 1) + ",TG 1-1,,false,,300,30,1,1,,0,0,0\n"
                + "1700000001000,40,Login,500,Error,TG 1-1,text,false,,300,30,1,1,http://x/login,30,0,5\n");

        ReportData data = new JtlParser().parse(jtl, "same-name");

        assertEquals(2, data.getTopLevelSampleCount());
        assertEquals(1, data.getTopLevelErrorCount());
    }

    @Test
    void aRowStandingForSeveralSamplesCountsItsFailuresInItsErrorGroup() throws IOException {
        // Review finding (2026-11-05): with Statistical mode (or sample_count) one row stands for 5
        // samples, 3 of them failed. The whole run counted 3 errors, its error group 1, so an overall
        // errorRate:code=500 rule read 14% beside an error rate of 43%
        File jtl = writeJtl("statistical.jtl",
                "timeStamp,elapsed,label,responseCode,responseMessage,threadName,success,SampleCount,ErrorCount\n"
                + "1700000000000,500,Search,500,Internal Server Error,TG 1-1,false,5,3\n"
                + "1700000001000,200,Search,200,OK,TG 1-1,true,2,0\n");

        ReportData data = new JtlParser().parse(jtl, "statistical");

        assertEquals(7, data.getTopLevelSampleCount());
        assertEquals(3, data.getTopLevelErrorCount());
        assertEquals(1, data.getErrorSummaries().size());
        assertEquals(3, data.getErrorSummaries().get(0).getOccurrenceCount(), "the row's three failures");
        assertEquals(3, data.getErrorSummaries().get(0).getTopLevelOccurrenceCount());
    }

    @Test
    void aTransactionCutOffBeforeItsNameEverCompletedKeepsItsRequestsInsideIt() throws IOException {
        // The review's real run (2026-11-05): "Stop Thread" on a sampler error ended a parent-on
        // "Checkout" in its first iteration, before any Checkout had completed, so its unmarked row is
        // the file's first. A listener in the plan counted 7 samples, 1 failed; -g read the cut-off rule
        // "marked earlier in the file" and counted Pay at the top level: 8 and 2
        File jtl = writeJtl("stopped-first.jtl", HEADER + "\n"
                + "1700000000000,598,Checkout,500,,Stopper 1-1,,false,,0,0,1,2,,0,0,0\n"
                + "1700000000000,598,Pay,500,Error,Stopper 1-1,text,false,,0,0,1,2,http://x/pay,0,0,0\n"
                + "1700000001000,300,Checkout,200," + tx(1, 0) + ",Shopper 2-1,,true,,0,0,1,1,,0,0,0\n"
                + "1700000001000,300,Pay,200,OK,Shopper 2-1,text,true,,0,0,1,1,http://x/pay,0,0,0\n");

        ReportData data = new JtlParser().parse(jtl, "stopped-first");

        assertEquals(2, data.getTopLevelSampleCount(), "the two Checkouts");
        assertEquals(1, data.getTopLevelErrorCount(), "the stopped one");
        assertEquals("Checkout", findSampler(data, "Pay").getParentSamplerName());
    }

    @Test
    void aTransactionCutOffAtTheTestEndKeepsItsRequestsInsideIt() throws IOException {
        // JMeter writes a transaction the test end cut off without the "Number of samples" message, its
        // requests still after it (E02: 20 rows, 40 requests). A listener in the plan received the
        // transaction with its requests inside: Search twice, here
        File jtl = writeJtl("cut-off.jtl", HEADER + "\n"
                + "1700000000000,300,Search,200," + tx(1, 0) + ",TG 1-1,,true,,300,30,1,1,,0,0,0\n"
                + "1700000000000,300,A,200,OK,TG 1-1,text,true,,300,30,1,1,http://x/a,20,0,5\n"
                + "1700000001000,300,Search,200,,TG 1-1,,true,,300,30,1,1,,0,0,0\n"
                + "1700000001000,150,A,200,OK,TG 1-1,text,true,,300,30,1,1,http://x/a,20,0,5\n"
                + "1700000001150,150,B,200,OK,TG 1-1,text,true,,300,30,1,1,http://x/b,20,0,5\n");

        ReportData data = new JtlParser().parse(jtl, "cut-off");

        assertEquals(2, data.getTopLevelSampleCount(), "the two transactions");
        assertEquals("Search", findSampler(data, "B").getParentSamplerName());
        assertEquals(4, data.getRequestSampleCount(),
                "the cut-off row has no marker, so it stays a request, as the run report counts it");
    }
}
