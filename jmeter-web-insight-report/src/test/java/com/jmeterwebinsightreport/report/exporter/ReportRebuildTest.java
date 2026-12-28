package com.jmeterwebinsightreport.report.exporter;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.jmeterwebinsightreport.core.model.ReportData;
import com.jmeterwebinsightreport.core.parser.JtlParser;
import com.jmeterwebinsightreport.core.util.RunIdentity;
import com.jmeterwebinsightreport.report.generator.ReportArtifacts;
import com.jmeterwebinsightreport.report.generator.ReportConfiguration;
import com.jmeterwebinsightreport.report.generator.WebInsightReportGenerator;
import org.apache.jmeter.util.JMeterUtils;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;

/**
 * {@link ReportRebuild} is the one rebuild {@code jmeter -g} and the listener panel's Rebuild button
 * both run, so what it writes from the goldens' committed inputs must be what the {@code -g} route
 * writes from them, whole: the collected payload and the CI/CD JSON. The route it is held to is
 * assembled here from the pieces the exporter always had - {@code JtlParser}, the exporter's own
 * {@code collectServerCsvIfGiven}, {@code WebInsightReportGenerator} - rather than through
 * {@code ReportRebuild} again, so a step the service drops or reorders shows up as a difference.
 *
 * <p>It also owns the cleanup of its scratch: the payload a CSV is collected into is deleted once
 * the report has read it, and a payload somebody gave as server data is theirs and never is.
 */
class ReportRebuildTest {

    private static final File JTL = new File("../test-plans/goldens/plain.jtl");
    private static final File CSV = new File("../test-plans/goldens/server-metrics.csv");
    private static final File ANNOTATIONS = new File("../test-plans/goldens/gate-server.json");
    private static final File PAYLOAD = new File("../test-plans/goldens/server-metrics.json");

    private static final Function<String, String> PROPS = JMeterUtils::getProperty;
    private static final Map<String, String> NO_ENV = Collections.emptyMap();
    private static final ObjectMapper JSON = new ObjectMapper();

    @TempDir
    Path work;

    /** As in {@code WebInsightDataExporterTest}: JMeterUtils' properties are null until loaded. */
    @BeforeAll
    static void initJMeterProperties() throws IOException {
        if (JMeterUtils.getJMeterProperties() == null) {
            File empty = File.createTempFile("wir-test-", ".properties");
            empty.deleteOnExit();
            JMeterUtils.loadJMeterProperties(empty.getAbsolutePath());
        }
    }

    /** Console lines a caller hands in, kept to be read back. */
    private static final class Captured {
        final ByteArrayOutputStream outBytes = new ByteArrayOutputStream();
        final ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
        final PrintStream out = new PrintStream(outBytes, true);
        final PrintStream err = new PrintStream(errBytes, true);
        final List<String> logged = new ArrayList<>();

        String out() {
            return new String(outBytes.toByteArray(), StandardCharsets.UTF_8);
        }

        String err() {
            return new String(errBytes.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private ReportConfiguration config(String dir, File serverData, File annotations) throws IOException {
        File outputDir = Files.createDirectories(work.resolve(dir)).toFile();
        ReportConfiguration config = new WebInsightDataExporter().buildConfiguration(outputDir);
        config.setAnnotationsFile(annotations);
        config.setServerMetricsFile(serverData);
        return config;
    }

    @Test
    void anAssertNamingNoComponentIsRefusedAndTheReportIsStillWritten() throws Exception {
        // It reached CsvSource.nearMiss with a null component, whose NullPointerException left
        // jmeter -g with no report at all - a server-file fault costing the client report.
        File annotations = work.resolve("orphan.json").toFile();
        Files.write(annotations.toPath(), ("{\"serverMetrics\":{\"components\":{\"db\":{\"type\":\"custom\"}},"
                + "\"asserts\":[{\"id\":\"orphan\",\"query\":\"cpu.pct\",\"reduce\":{\"kind\":\"max\"},"
                + "\"fail\":{\"gt\":90}}]}}").getBytes(StandardCharsets.UTF_8));
        ReportConfiguration config = config("orphan", CSV, annotations);
        Captured captured = new Captured();
        ReportData parsed = ReportRebuild.parse(JTL, config, PROPS);
        ReportRebuild.readCompanionFiles(config, config.getOutputDirectory(), JTL, parsed,
                PROPS, captured.out, captured.err, NO_ENV, ReportRebuild.Route.LISTENER_PANEL);
        assertNull(config.getServerDataProblem(), captured.err());
        ReportRebuild.generateAndAnnounce(config, parsed, JTL.getPath().replace(File.separatorChar, '/'),
                captured.out, captured.logged::add);
        JsonNode json = JSON.readTree(new File(config.getOutputDirectory(), "web-insight-report.json"));
        JsonNode orphan = json.get("serverAsserts").get(0);
        assertEquals("orphan", orphan.get("id").asText(), json.toString());
        assertEquals("INVALID_RULE", orphan.get("notJudged").asText(), orphan.toString());
    }

    @Test
    void theServiceWritesWhatTheGRouteWritesFromTheGoldensInputs() throws Exception {
        // The service, as the button runs it: its streams, its log, no JMeter console.
        ReportConfiguration service = config("service", CSV, ANNOTATIONS);
        Captured captured = new Captured();
        ReportData parsed = ReportRebuild.parse(JTL, service, PROPS);
        ReportRebuild.readCompanionFiles(service, service.getOutputDirectory(), JTL, parsed,
                PROPS, captured.out, captured.err, NO_ENV, ReportRebuild.Route.LISTENER_PANEL);
        assertNull(service.getServerDataProblem(), captured.err());
        File collected = service.getCollectedServerPayload();
        assertNotNull(collected, "a CSV was collected into a payload of the rebuild's own");
        assertEquals(collected, service.getServerMetricsFile());
        JsonNode servicePayload = JSON.readTree(collected);
        ReportArtifacts serviceArtifacts = ReportRebuild.generateAndAnnounce(service, parsed,
                JTL.getPath().replace(File.separatorChar, '/'), captured.out, captured.logged::add);

        // The -g route, from the exporter's own pieces.
        ReportConfiguration g = config("g", CSV, ANNOTATIONS);
        ReportData gParsed = new JtlParser().parse(JTL, g.getReportTitle());
        new WebInsightDataExporter().collectServerCsvIfGiven(g, JTL, gParsed);
        assertNull(g.getServerDataProblem());
        File gCollected = g.getServerMetricsFile();
        JsonNode gPayload = JSON.readTree(gCollected);
        ReportArtifacts gArtifacts;
        try {
            gArtifacts = new WebInsightReportGenerator(g).generateReport(gParsed);
        } finally {
            Files.deleteIfExists(gCollected.toPath());
        }

        // The same run, the same collection, the same report. The payload is compared whole: both
        // are stamped with the CSV's own time, so even the collectionId agrees.
        assertEquals(RunIdentity.of(gParsed), RunIdentity.of(parsed));
        assertEquals(RunIdentity.of(parsed), servicePayload.get("runId").asText());
        assertEquals(gPayload, servicePayload, "the collected payload, whole");

        JsonNode serviceJson = JSON.readTree(serviceArtifacts.file(ReportArtifacts.Kind.JSON));
        JsonNode gJson = JSON.readTree(gArtifacts.file(ReportArtifacts.Kind.JSON));
        assertEquals(gJson.get("runId"), serviceJson.get("runId"));
        assertEquals("FAIL", serviceJson.get("serverStatus").asText(), "the server side was judged");
        assertEquals(canonical(gJson), canonical(serviceJson), "the CI/CD JSON, whole");

        // The collector spoke through the streams it was handed, in its own words, and the report's
        // block followed on the same stream; the marker went to the log as well.
        assertTrue(captured.out().contains("wir-collect: run window "), captured.out());
        assertTrue(captured.out().contains("wir-collect: wrote "), captured.out());
        assertTrue(captured.out().contains(serviceArtifacts.successMarker()), captured.out());
        assertTrue(captured.out().indexOf("wir-collect: wrote ")
                < captured.out().indexOf(serviceArtifacts.successMarker()), captured.out());
        assertEquals(serviceArtifacts.successMarker(), captured.logged.get(0));

        // The scratch payload is gone once the report has read it, and forgotten.
        assertFalse(collected.exists(), "the temporary payload outlived the report: " + collected);
        assertNull(service.getCollectedServerPayload());
    }

    @Test
    void aPayloadGivenAsServerDataIsReadAndKept() throws Exception {
        // A copy, so a regression deletes a scratch file rather than a committed golden.
        File given = work.resolve("server-metrics.json").toFile();
        Files.copy(PAYLOAD.toPath(), given.toPath());
        ReportConfiguration config = config("payload", given, ANNOTATIONS);
        Captured captured = new Captured();

        ReportData parsed = ReportRebuild.parse(JTL, config, PROPS);
        ReportRebuild.readCompanionFiles(config, config.getOutputDirectory(), JTL, parsed,
                PROPS, captured.out, captured.err, NO_ENV, ReportRebuild.Route.LISTENER_PANEL);
        assertNull(config.getCollectedServerPayload(), "nothing was collected: the file is a payload");
        assertEquals(given, config.getServerMetricsFile());
        ReportArtifacts artifacts = ReportRebuild.generateAndAnnounce(config, parsed, null,
                captured.out, null);

        assertTrue(given.isFile(), "the user's payload was deleted");
        assertFalse(captured.out().contains("wir-collect:"), captured.out());
        assertEquals("FAIL", JSON.readTree(artifacts.file(ReportArtifacts.Kind.JSON)).get("serverStatus").asText(),
                "the given payload was read and judged");
    }

    @Test
    void aRefusedCollectionLeavesNoScratchFileAndSaysWhyOnTheStreamsItWasGiven() throws Exception {
        // An annotations file with client rules only: the collector refuses, in its words, on err.
        File clientOnly = new File("../test-plans/goldens/gate-mixed.json");
        ReportConfiguration config = config("refused", CSV, clientOnly);
        Captured captured = new Captured();
        Set<String> before = scratchPayloads();

        ReportData parsed = ReportRebuild.parse(JTL, config, PROPS);
        ReportRebuild.readCompanionFiles(config, config.getOutputDirectory(), JTL, parsed,
                PROPS, captured.out, captured.err, NO_ENV, ReportRebuild.Route.COMMAND_LINE);

        assertTrue(captured.err().contains("wir-collect: "), captured.err());
        // D5. The collector's reason, carried into the problem the page, the JSON and JUnit print - it was
        // "the wir-collect lines on the console say why", and a CI artifact may keep no console. The
        // line names the annotations file by its absolute path; the problem names it by its file name,
        // as the published page names no local path.
        String problem = config.getServerDataProblem();
        assertTrue(problem.startsWith("the server CSV server-metrics.csv could not be collected: gate-mixed.json"
                + " declares no serverMetrics.asserts and no component of a catalogue type ("), problem);
        assertTrue(problem.endsWith(") - nothing to collect"), problem);
        assertTrue(captured.err().contains(clientOnly.getAbsolutePath()), "the console keeps the path: " + captured.err());
        assertFalse(problem.contains(clientOnly.getAbsoluteFile().getParent()), problem);
        assertNull(config.getServerMetricsFile());
        assertNull(config.getCollectedServerPayload());
        Set<String> after = scratchPayloads();
        after.removeAll(before);
        // The folder is the computer's: a report that another process builds from a server CSV at this moment (the
        // regression's goldens and fixtures do) has its own file there, and takes it away. One of this JVM stays.
        for (long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(30); !after.isEmpty()
                && System.nanoTime() < until; after.retainAll(scratchPayloads())) {
            Thread.sleep(100);
        }
        assertEquals(Collections.emptySet(), after, "the refused collection's temporary file was left behind");
    }

    /**
     * A reader property past step reaches the collection as its flag does on the command line: only
     * step and columns were ever passed through -g or Rebuild by a test, and C39-C41 run the other
     * flags through wir-collect.sh alone (Stage 6, the audit). E27's Datadog export, as C41 reads it:
     * {@code from=datadog} through the properties must write the payload {@code --from datadog} writes.
     */
    @Test
    void aFromPropertyCollectsWhatWirCollectsFromFlagCollects() throws Exception {
        File csv = new File("../test-plans/server-catalogue/e27-datadog.csv");
        File annotations = new File("../test-plans/server-catalogue/e27-server.json");
        Function<String, String> props = name -> "webinsight.report.servermetrics.from".equals(name) ? "datadog"
                : "webinsight.report.servermetrics.step".equals(name) ? "1s" : PROPS.apply(name);
        ReportConfiguration config = config("from-datadog", csv, annotations);
        Captured captured = new Captured();
        ReportRebuild.collectServerCsvIfGiven(config, JTL, null, props, captured.out, captured.err, NO_ENV,
                ReportRebuild.Route.COMMAND_LINE);
        assertNull(config.getServerDataProblem(), captured.err());

        File standalone = work.resolve("from-datadog-standalone.json").toFile();
        Captured quiet = new Captured();
        assertEquals(0, com.jmeterwebinsightreport.WirCollect.run(new String[] {"--jtl", JTL.getPath(),
                "--annotations", annotations.getPath(), "--out", standalone.getPath(), "--csv", csv.getPath(),
                "--from", "datadog", "--step", "1s", "--no-wait", "--test-name", config.getReportTitle(),
                "--collected-at", java.time.Instant.ofEpochMilli(csv.lastModified()).toString()},
                quiet.out, quiet.err, NO_ENV), quiet.err());

        JsonNode inProcess = JSON.readTree(config.getServerMetricsFile());
        JsonNode fromFlag = JSON.readTree(standalone);
        assertEquals("datadog", inProcess.get("sources").get(0).get("from").asText(), inProcess.get("sources").toString());
        boolean converted = false;
        for (JsonNode series : inProcess.get("series")) {
            converted |= series.hasNonNull("readAs");
        }
        assertTrue(converted, "a series read under Datadog's name: " + inProcess.get("series"));
        assertEquals(fromFlag.get("series"), inProcess.get("series"));
        assertEquals(fromFlag, inProcess, "the whole payload");
    }

    @Test
    void aCollectorRefusalNamesItsReasonInTheProblemText() throws Exception {
        // D5 (S4 W3): a long CSV given webinsight.report.servermetrics.columns without .layout. The
        // collector refuses on the console; the page, the JSON finding and JUnit said only that its
        // lines say why.
        File columns = work.resolve("columns.csv").toFile();
        Files.write(columns.toPath(), "header,series\n".getBytes(StandardCharsets.UTF_8));
        Function<String, String> props = name -> "webinsight.report.servermetrics.columns".equals(name)
                ? columns.getAbsolutePath() : PROPS.apply(name);
        ReportConfiguration config = config("columns-no-layout", CSV, ANNOTATIONS);
        Captured captured = new Captured();
        ReportRebuild.collectServerCsvIfGiven(config, JTL, null, props, captured.out, captured.err, NO_ENV,
                ReportRebuild.Route.COMMAND_LINE);
        assertTrue(captured.err().contains("wir-collect: --columns goes with --layout wide"), captured.err());
        assertEquals("the server CSV server-metrics.csv could not be collected: --columns goes with --layout wide"
                + " - a long file's column names are --csv-columns", config.getServerDataProblem());
        assertNull(config.getServerMetricsFile());
    }

    @Test
    void theRefusalIsTheCollectorsLastLineWithEveryPathItWasGivenReducedToItsFileName() {
        List<String> paths = Arrays.asList("D:\\runs\\r1\\annotations.json", "/home/ci/run/results.jtl");
        // Findings come first, the refusal last; the usage lines that follow a flag refusal are not ours.
        assertEquals("annotations.json declares nothing, results.jtl has samples",
                ReportRebuild.refusalOf("wir-collect: WARNING a finding\n"
                        + "wir-collect: D:\\runs\\r1\\annotations.json declares nothing, /home/ci/run/results.jtl has samples\r\n"
                        + "usage: wir-collect --jtl <results.jtl>\n", paths));
        assertNull(ReportRebuild.refusalOf("usage: wir-collect\n", paths), "no line of the collector's: none");
    }

    @Test
    void eachRouteIsSentWhereItsExplanationIs() throws Exception {
        File clientOnly = new File("../test-plans/goldens/gate-mixed.json");
        ReportConfiguration refused = config("panel-refused", CSV, clientOnly);
        Captured captured = new Captured();
        ReportRebuild.readCompanionFiles(refused, refused.getOutputDirectory(), JTL,
                ReportRebuild.parse(JTL, refused, PROPS), PROPS, captured.out, captured.err, NO_ENV,
                ReportRebuild.Route.LISTENER_PANEL);
        // The button captured the collector's lines for its dialog, and the problem carries the reason
        // itself, as -g's does.
        assertTrue(refused.getServerDataProblem().startsWith("the server CSV server-metrics.csv could not be"
                + " collected: gate-mixed.json declares no serverMetrics.asserts"), refused.getServerDataProblem());

        // A CSV with no annotations file anywhere: -g names the properties, the button its own fields (spec 005:
        // the server asserts file first, the file that is about the server).
        ReportConfiguration g = config("g-no-annotations", CSV, null);
        ReportRebuild.collectServerCsvIfGiven(g, JTL, null, PROPS, captured.out, captured.err, NO_ENV,
                ReportRebuild.Route.COMMAND_LINE);
        assertEquals("the server data server-metrics.csv is a CSV, and no server asserts file or annotations file"
                + " says what to read from it - give webinsight.report.serverasserts or webinsight.report.annotations"
                + " too", g.getServerDataProblem());
        ReportConfiguration panel = config("panel-no-annotations", CSV, null);
        ReportRebuild.collectServerCsvIfGiven(panel, JTL, null, PROPS, captured.out, captured.err, NO_ENV,
                ReportRebuild.Route.LISTENER_PANEL);
        assertTrue(panel.getServerDataProblem().endsWith(" - name one in the listener's Server Asserts File or"
                + " Annotations File field (or webinsight.report.serverasserts)"), panel.getServerDataProblem());
    }

    /** Spec 005: G4's file split in two - everything but serverMetrics, and a document holding only serverMetrics. */
    private File[] splitAnnotations() throws IOException {
        ObjectNode whole = (ObjectNode) JSON.readTree(ANNOTATIONS);
        ObjectNode client = whole.deepCopy();
        JsonNode block = client.remove("serverMetrics");
        ObjectNode server = JSON.createObjectNode();
        server.set("serverMetrics", block);
        File clientFile = work.resolve("client.json").toFile();
        File serverFile = work.resolve("server.json").toFile();
        JSON.writeValue(clientFile, client);
        JSON.writeValue(serverFile, server);
        return new File[] {clientFile, serverFile};
    }

    /** The service, as the button runs it, over the goldens' CSV: the payload it collected and the JSON it wrote. */
    private JsonNode[] rebuild(String dir, File annotations, File serverAsserts) throws Exception {
        ReportConfiguration config = config(dir, CSV, annotations);
        config.setServerAssertsFile(serverAsserts);
        Captured captured = new Captured();
        ReportData parsed = ReportRebuild.parse(JTL, config, PROPS);
        ReportRebuild.readCompanionFiles(config, config.getOutputDirectory(), JTL, parsed,
                PROPS, captured.out, captured.err, NO_ENV, ReportRebuild.Route.LISTENER_PANEL);
        assertNull(config.getServerDataProblem(), captured.err());
        JsonNode payload = JSON.readTree(config.getServerMetricsFile());
        ReportArtifacts artifacts = ReportRebuild.generateAndAnnounce(config, parsed, null, captured.out, null);
        return new JsonNode[] {payload, JSON.readTree(artifacts.file(ReportArtifacts.Kind.JSON))};
    }

    @Test
    void aServerAssertsFileGivesTheReportItsOneFileGives() throws Exception {
        // Spec 005, User Story 1: the CSV is collected from the server asserts file, and the run is judged as
        // the one file judges it, G4's requiresLoad conditions included (C5: they name nothing in the other file).
        File[] split = splitAnnotations();
        JsonNode[] one = rebuild("one-file", ANNOTATIONS, null);
        JsonNode[] two = rebuild("two-files", split[0], split[1]);
        assertEquals(one[0], two[0], "the collected payload, whole");
        assertEquals("FAIL", two[1].get("serverStatus").asText(), "the server side was judged");
        assertEquals(canonical(one[1]), canonical(two[1]), "the CI/CD JSON, whole");
    }

    @Test
    void theServerAssertsFileIsTheCollectionsWhenTheAnnotationsFileHasNoBlock() throws Exception {
        // The client file alone declares nothing to collect; with the server file beside it the CSV is
        // collected from that file and not refused.
        File[] split = splitAnnotations();
        ReportConfiguration config = config("server-file-only-collects", CSV, split[0]);
        config.setServerAssertsFile(split[1]);
        Captured captured = new Captured();
        ReportRebuild.collectServerCsvIfGiven(config, JTL, null, PROPS, captured.out, captured.err, NO_ENV,
                ReportRebuild.Route.COMMAND_LINE);
        assertNull(config.getServerDataProblem(), captured.err());
        assertNotNull(config.getCollectedServerPayload());
        Files.deleteIfExists(config.getCollectedServerPayload().toPath());
    }

    @Test
    void theConfigurationReadsTheServerAssertsPropertyThenTheListenersResolvedOne() throws IOException {
        File outputDir = Files.createDirectories(work.resolve("config")).toFile();
        Function<String, String> property = name -> "webinsight.report.serverasserts".equals(name) ? "s.json"
                : WebInsightDataExporter.RESOLVED_SERVER_ASSERTS_PROPERTY.equals(name) ? "listener.json" : null;
        assertEquals(new File("s.json"), ReportRebuild.configuration(outputDir, property, w -> { }).getServerAssertsFile(),
                "-J first, as for the annotations file");
        Function<String, String> resolvedOnly = name ->
                WebInsightDataExporter.RESOLVED_SERVER_ASSERTS_PROPERTY.equals(name) ? "listener.json" : null;
        assertEquals(new File("listener.json"),
                ReportRebuild.configuration(outputDir, resolvedOnly, w -> { }).getServerAssertsFile(),
                "then the file the listener judged against in this JVM (a GUI field the exporter cannot see)");
        assertNull(ReportRebuild.configuration(outputDir, name -> null, w -> { }).getServerAssertsFile(),
                "never auto-detected");
    }

    private static Set<String> scratchPayloads() {
        String[] names = new File(System.getProperty("java.io.tmpdir"))
                .list((dir, name) -> name.startsWith("wir-server-metrics-"));
        assertNotNull(names, "the temporary folder could not be read");
        return new HashSet<>(Arrays.asList(names));
    }

    /**
     * The JSON with what two reports of one run written into two directories legitimately differ
     * in taken out, as {@code canonicalise-artifact.py} takes it out for the goldens: when it was
     * generated, where, and each artifact's path reduced to its file name.
     */
    private static JsonNode canonical(JsonNode json) {
        ObjectNode copy = json.deepCopy();
        copy.remove("generatedAt");
        JsonNode artifacts = copy.get("artifacts");
        if (artifacts instanceof ObjectNode) {
            ((ObjectNode) artifacts).remove("outputDirectory");
            for (Iterator<JsonNode> it = artifacts.elements(); it.hasNext(); ) {
                JsonNode entry = it.next();
                if (entry instanceof ArrayNode) {
                    for (JsonNode item : entry) {
                        stripPath(item);
                    }
                } else {
                    stripPath(entry);
                }
            }
        }
        return copy;
    }

    private static void stripPath(JsonNode node) {
        if (node instanceof ObjectNode && node.has("path")) {
            String path = node.get("path").asText();
            ((ObjectNode) node).put("path", path.substring(Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\')) + 1));
        }
    }

    @Test
    void sampleresultTimestampStartIsReadAsJMeterReadsABoolean() {
        // B3. JMeterUtils.getPropDefault: true/t or 1 is true, false/f or another number false, anything
        // else its default, false. Absent is the shipped jmeter.properties' true.
        assertTrue(ReportRebuild.stampedAtStart(null));
        for (String yes : new String[]{"true", "TRUE", " t ", "1"}) {
            assertTrue(ReportRebuild.stampedAtStart(yes), yes);
        }
        for (String no : new String[]{"false", "F", "0", "2", "maybe", ""}) {
            assertFalse(ReportRebuild.stampedAtStart(no), no);
        }
    }

    @Test
    void theFailureMessagePropertyIsReadAsJMetersHtmlReportReadsIt() {
        // E1: ErrorsSummaryConsumer reads it with getPropDefault(..., true): unreadable is its default, true
        assertTrue(ReportRebuild.failureMessageTypesErrors(null));
        for (String yes : new String[]{"true", " T ", "1", "maybe", ""}) {
            assertTrue(ReportRebuild.failureMessageTypesErrors(yes), yes);
        }
        for (String no : new String[]{"false", "f", "0", "2"}) {
            assertFalse(ReportRebuild.failureMessageTypesErrors(no), no);
        }
    }

    /**
     * F-859: JMeter adds to a results file that is there. The report is of all of it and is written as before; the terminal
     * and the page say that it seems to hold more than one run, and what shows it. The same of a baseline.
     */
    @Test
    void theTerminalAndThePageSayThatAFileSeemsToHoldTwoRuns() throws IOException {
        List<String> one = new ArrayList<>(List.of("timeStamp,elapsed,label,responseCode,responseMessage,threadName,success,bytes,allThreads"));
        for (int user = 1; user <= 3; user++) {
            // They start one after another and end one after another
            one.add(1_700_000_000_000L + 1000 * user + ",100,GET /a,200,OK,Users 1-" + user + ",true,9," + user);
        }
        for (int user = 1; user <= 3; user++) {
            one.add(1_700_000_010_000L + 1000 * user + ",100,GET /b,200,OK,Users 1-" + user + ",true,9," + (4 - user));
        }
        List<String> two = new ArrayList<>(one);
        one.subList(1, one.size()).forEach(row -> two.add(Long.parseLong(row.substring(0, 13)) + 600_000 + row.substring(13)));
        Path file = Files.write(work.resolve("one-run.jtl"), one);
        List<String> said = new ArrayList<>();
        Map<String, String> settings = new java.util.HashMap<>(Map.of("webinsight.report.filename", "report.html",
                "webinsight.report.rundata", "true", "webinsight.report.baseline", file.toString()));
        ReportConfiguration config = ReportRebuild.configuration(work.toFile(), settings::get, said::add);
        ReportRebuild.generateAndAnnounce(config, ReportRebuild.parse(file.toFile(), config, settings::get), null, System.out, null);
        assertEquals(List.of(), said, "one run");
        assertFalse(Files.readString(work.resolve("report.html")).contains("econdRunNote\">"), "and no note on its page");

        file = Files.write(work.resolve("two-runs.jtl"), two);
        settings.put("webinsight.report.baseline", file.toString());
        config = ReportRebuild.configuration(work.toFile(), settings::get, said::add);
        ReportData data = ReportRebuild.parse(file.toFile(), config, settings::get);
        assertNotNull(ReportRebuild.generateAndAnnounce(config, data, null, System.out, null).html(), "the report is written");

        assertEquals(12, data.getMetadata().getTotalSamples(), "one report of both");
        assertEquals(2, said.size(), () -> "one line of the run and one of the baseline: " + said);
        assertTrue(said.get(0).startsWith("The results file seems to hold more than one run, one written behind the other. Nothing ran from "), said.get(0));
        assertTrue(said.get(0).contains(" (9m 48s). JMeter's count of running threads right before that was only 1, and yet 3 threads,"
                + " such as Users 1-1, have samples both before and after it"), said.get(0));
        assertTrue(said.get(1).startsWith("The baseline's results file seems to hold more than one run"), said.get(1));
        assertFalse(said.toString().contains("{"), "every place is filled: " + said);
        String page = Files.readString(work.resolve("report.html"));
        assertTrue(page.contains("id=\"secondRunNote\">The results file seems to hold more than one run"), "under the summary");
        assertTrue(page.contains("id=\"baselineSecondRunNote\">The baseline"), "on the Compare tab");
        assertEquals(3, ReportRebuild.parseRunData(work.resolve("report-run-data.jsonl.gz").toFile(), config, name -> null)
                .getMetadata().getSecondRun().getThreads(), "in the run data");
    }

    /**
     * F-844, F-845: transactions around each other that took no time. Nothing in the file tells one with a parent sample
     * from one without inside the next: the report says how many, once on the terminal and once under the summary, and the
     * same of its baseline on the Compare tab. The run data written from the file says it too.
     */
    @Test
    void theTerminalSaysThatSomeTransactionsCanBeReadTwoWays() throws IOException {
        List<String> rows = new ArrayList<>(List.of("timeStamp,elapsed,label,responseCode,responseMessage,threadName,success,bytes,Latency,IdleTime"));
        String one = ",200,\"Number of samples in transaction : 1, number of failing samples : 0\",Users 1-1,true,0,0,0";
        for (long at = 1_700_000_000_000L; rows.size() < 40; at += 20) {
            rows.addAll(List.of(at + ",0,Outer" + one, at + ",0,Inner" + one, at + ",0,Set,200,OK,Users 1-1,true,0,0,0",
                    at + ",10,GET /a,200,OK,Users 1-1,true,9,9,0"));
        }
        Path file = Files.write(work.resolve("two-ways.jtl"), rows);
        List<String> said = new ArrayList<>();
        Map<String, String> settings = Map.of("webinsight.report.filename", "report.html", "webinsight.report.rundata", "true",
                "webinsight.report.baseline", file.toString());
        ReportConfiguration config = ReportRebuild.configuration(work.toFile(), settings::get, said::add);
        ReportRebuild.generateAndAnnounce(config, ReportRebuild.parse(file.toFile(), config, settings::get), null, System.out, null);

        assertEquals(2, said.size(), () -> "one line of the run and one of the baseline: " + said);
        assertTrue(said.get(0).startsWith("For 10 of its transactions and requests the results file does not show whether"), said.get(0));
        assertTrue(said.get(1).startsWith("For 10 of the baseline's transactions and requests its results file does not show"), said.get(1));
        String page = Files.readString(work.resolve("report.html"));
        assertTrue(page.contains("id=\"transactionsNote\">" + said.get(0).substring(0, 40)), "under the summary");
        assertTrue(page.contains("id=\"baselineTransactionsNote\">For 10 of the baseline"), "on the Compare tab");

        assertEquals(10, ReportRebuild.parseRunData(work.resolve("report-run-data.jsonl.gz").toFile(), config, name -> null)
                .getMetadata().getTransactionsNotKnown(), "in the run data");
    }

    private static final String COLUMNS = "timeStamp,elapsed,label,responseCode,responseMessage,threadName,success,bytes,Latency,IdleTime";
    private static final String ONE_STEP = ",200,\"Number of samples in transaction : 1, number of failing samples : 0\",Users 1-1,true,9,0,0";

    /** Order &gt; Pay &gt; Card, both with a parent sample: {@code finished} passes, and the users the end cut off in the pause before Card. */
    private static List<String> orders(int finished, int cutOff) {
        List<String> rows = new ArrayList<>(List.of(COLUMNS));
        long at = 1_798_383_869_000L;
        for (int i = 0; i < finished; i++, at += 100) {
            rows.addAll(List.of(at + ",80,Order" + ONE_STEP, at + ",80,Pay" + ONE_STEP, at + ",80,Card,200,OK,Users 1-1,true,9,70,0"));
        }
        for (int i = 0; i < cutOff; i++, at++) {
            rows.addAll(List.of(at + ",-" + at + ",Order,,,Users 1-" + i + ",true,0,0,0", at + ",0,Pay,,,Users 1-" + i + ",true,0,0,0"));
        }
        return rows;
    }

    /**
     * F-871, the owner's choice: the numbers are JMeter's, so the average is minus some hundred billion ms and a limit on it
     * passes; the page and the terminal say so and why.
     */
    @Test
    void aHugeNegativeTimeStaysInTheAverageAndIsWarnedAbout() throws IOException {
        Path file = Files.write(work.resolve("cut-off.jtl"), orders(10, 3));
        Path rules = Files.writeString(work.resolve("rules.json"), "{\"assertions\":[{\"target\":{\"scope\":\"overall\"},\"metric\":\"mean\",\"fail\":{\"gt\":50}}]}");
        List<String> said = new ArrayList<>();
        Map<String, String> settings = Map.of("webinsight.report.filename", "report.html", "webinsight.report.rundata", "true",
                "webinsight.report.baseline", file.toString(), "webinsight.report.annotations", rules.toString());
        ReportConfiguration config = ReportRebuild.configuration(work.toFile(), settings::get, said::add);
        ReportData run = ReportRebuild.parse(file.toFile(), config, settings::get);
        ReportArtifacts report = ReportRebuild.generateAndAnnounce(config, run, null, System.out, null);

        assertTrue(run.getWholeRun().getMeanResponseTime() < -100_000_000_000d, "as JMeter shows it");
        assertEquals("PASS", report.gate().status().name(), "and an assert judges that number");
        assertFalse(report.anyGateFailsBuild());

        assertEquals(2, said.size(), () -> "one line of the run and one of the baseline: " + said);
        String wrong = " average, minimum and standard deviation of Order (3 rows) and the whole run are wrong";
        assertTrue(said.get(0).startsWith("The" + wrong + ": JMeter wrote a huge negative time for each user"), said.get(0));
        assertTrue(said.get(1).startsWith("The baseline's" + wrong + ", and so is the difference to this run: JMeter"), said.get(1));
        String page = Files.readString(work.resolve("report.html")).replace("&#39;", "'");
        assertTrue(page.contains("id=\"noEndNote\">" + said.get(0) + "</p>"), "under the summary");
        assertTrue(page.contains("id=\"baselineNoEndNote\">" + said.get(1) + "</p>"), "on the Compare tab");

        List<String> again = new ArrayList<>();
        ReportConfiguration fromRunData = ReportRebuild.configuration(work.toFile(), Map.of("webinsight.report.filename", "again.html")::get, again::add);
        ReportRebuild.generateAndAnnounce(fromRunData, ReportRebuild.parseRunData(work.resolve("report-run-data.jsonl.gz").toFile(),
                fromRunData, name -> null), null, System.out, null);
        assertEquals(said.subList(0, 1), again, "built from the run data");
    }

    /** A healthy run says nothing: nor does a time a few ms below 0 (the clock was set), nor a cut-off transaction of 0 ms. */
    @Test
    void anOrdinaryRunHasNoSuchWarning() throws IOException {
        List<String> rows = orders(10, 0);
        rows.add("1798383871000,-4,Search,200,OK,Users 1-1,true,9,0,0");
        rows.add("1798383871000,0,Order,,,Users 1-1,true,0,0,0");
        Path file = Files.write(work.resolve("healthy.jtl"), rows);
        List<String> said = new ArrayList<>();
        ReportConfiguration config = ReportRebuild.configuration(work.toFile(), Map.of("webinsight.report.filename", "report.html")::get, said::add);
        ReportRebuild.generateAndAnnounce(config, ReportRebuild.parse(file.toFile(), config, name -> null), null, System.out, null);

        assertEquals(List.of(), said);
        assertFalse(Files.readString(work.resolve("report.html")).contains("id=\"noEndNote\""));
    }

    @Test
    void theWarningNamesTheFiveTransactionsWithTheMostRows() throws IOException {
        List<String> rows = orders(1, 1);
        long at = 1_798_383_880_000L;
        for (int i = 0; i < 6; i++) {
            for (int times = 0; times <= i; times++, at++) {
                rows.add(at + ",-" + at + ",Flow " + i + ",,,Users 1-1,true,0,0,0");
            }
        }
        Path file = Files.write(work.resolve("many.jtl"), rows);
        List<String> said = new ArrayList<>();
        ReportConfiguration config = ReportRebuild.configuration(work.toFile(), Map.of("webinsight.report.filename", "report.html")::get, said::add);
        ReportRebuild.generateAndAnnounce(config, ReportRebuild.parse(file.toFile(), config, name -> null), null, System.out, null);

        assertTrue(said.size() == 1 && said.get(0).contains(
                " of Flow 5 (6 rows), Flow 4 (5 rows), Flow 3 (4 rows), Flow 2 (3 rows), Flow 1 (2 rows), 2 more and the whole run are"),
                said.toString());
    }
}
