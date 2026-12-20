package com.jmeterwebinsightreport.report.relations;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.jmeterwebinsightreport.core.model.ReportData;
import com.jmeterwebinsightreport.core.parser.JtlParser;
import com.jmeterwebinsightreport.report.gate.GateEvaluation;
import com.jmeterwebinsightreport.report.template.ReportDataSerializer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Relations that always hold (M-WIR-CALCULATIONS-03, check family W16): a thousand generated results files, each held
 * to what must be true of any report of any file, through the exporter's own parse ({@link JtlParser}) and the two
 * documents every surface reads (the page's chart data and the CI/CD JSON).
 *
 * <ul>
 *   <li>W16-001: the same file shuffled gives the same report;</li>
 *   <li>W16-002: a file split in two adds up;</li>
 *   <li>W16-003: p90 ≤ p95 ≤ p99 ≤ max, and every other percentile in its place;</li>
 *   <li>W16-004: a chart's bins sum to the sample count;</li>
 *   <li>W16-005: a value exactly on a bin edge (50, 100 ms) lands in the bin it starts.</li>
 * </ul>
 * W16-006, a wider time step over the 1-second data, is the page's arithmetic and lives beside it,
 * {@code test-plans/js-unit/relations-time-step.test.js}.
 *
 * <p>Each relation also has a planted fault, a report changed in the one place the relation watches, which its check
 * must refuse: a check that cannot fail proves nothing.
 */
class RelationsThatAlwaysHoldTest {

    /** How many files each relation is held over. */
    static final int FILES = 1000;

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final ReportDataSerializer SERIALIZER = new ReportDataSerializer();

    @TempDir
    static Path dir;

    /** A file's two documents. */
    static final class Report {
        final JsonNode chart;
        final JsonNode cicd;

        Report(JsonNode chart, JsonNode cicd) {
            this.chart = chart;
            this.cicd = cicd;
        }
    }

    /** The report of a file, as `jmeter -g` builds it: the exporter's parse, then the page's and the pipeline's documents. */
    static Report report(GeneratedResultsFile file) throws IOException {
        Path jtl = dir.resolve("results-" + file.number + ".jtl");
        Files.write(jtl, file.csv().getBytes(StandardCharsets.UTF_8));
        ReportData data = new JtlParser().parse(jtl.toFile(), "relations");
        Files.delete(jtl);
        String chart = SERIALIZER.serializeChartData(data, null, null, GateEvaluation.none(), null, null);
        String cicd = SERIALIZER.serializeCiCdJson(data, null, null);
        return new Report(MAPPER.readTree(chart), MAPPER.readTree(cicd));
    }

    /** One relation's outcome over the files. */
    private static final class Tally {
        final String check;
        final List<String> failures = new ArrayList<>();
        int files;
        long checks;

        Tally(String check) {
            this.check = check;
        }

        void add(GeneratedResultsFile file, Relations.Problems p) {
            files++;
            checks += p.checks;
            if (!p.ok()) {
                failures.add(file + ": " + String.join("; ", p.found.subList(0, Math.min(3, p.found.size()))));
            }
        }

        void end() {
            System.out.println(check + ": " + files + " generated files, " + checks + " comparisons, "
                    + failures.size() + " files broke the relation");
            if (!failures.isEmpty()) {
                fail(check + " broke on " + failures.size() + " of " + files + " files:\n  "
                        + String.join("\n  ", failures.subList(0, Math.min(10, failures.size()))));
            }
            assertTrue(files == FILES, check + " judged " + files + " files, not " + FILES);
            assertTrue(checks > files, check + " compared almost nothing: " + checks + " comparisons");
        }
    }

    private static final Tally SHUFFLE = new Tally("W16-001 shuffle");
    private static final Tally SPLIT = new Tally("W16-002 split");
    private static final Tally ORDER = new Tally("W16-003 percentile order");
    private static final Tally BINS = new Tally("W16-004 bins sum");
    private static final Tally EDGES = new Tally("W16-005 bin edges");
    private static final long[] ON_EDGE = new long[GeneratedResultsFile.BIN_EDGES.length];

    /**
     * Each file's report is built once and held to all five relations, with the reports of its shuffle and of its two
     * halves: four reports a file, where a pass per relation built eight (about 12 s against 24 on the PC that wrote
     * it). Each test then says what its relation found.
     */
    @BeforeAll
    static void holdEveryFileToEveryRelation() throws IOException {
        for (int n = 0; n < FILES; n++) {
            GeneratedResultsFile file = GeneratedResultsFile.number(n);
            Report original = report(file);
            SHUFFLE.add(file, shuffleHolds(original, report(file.shuffled(new Random(file.seed ^ 0x5A5A5A5AL)))));
            List<GeneratedResultsFile> halves = file.split(new Random(file.seed ^ 0x3C3C3C3CL));
            SPLIT.add(file, Relations.splitAddsUp(original.chart, report(halves.get(0)).chart,
                    report(halves.get(1)).chart));
            ORDER.add(file, Relations.percentilesInOrder(original.chart, original.cicd, batched(file)));
            BINS.add(file, Relations.binsSumToSamples(original.chart, file));
            EDGES.add(file, Relations.edgesLandWhereTheDocsSay(original.chart, file, ON_EDGE));
        }
    }

    @Test
    void w16_001_theSameFileShuffledGivesTheSameReport() {
        SHUFFLE.end();
    }

    static Relations.Problems shuffleHolds(Report original, Report shuffled) {
        Relations.Problems chart = Relations.sameReport("chartData",
                Relations.canonicalChartData(original.chart), Relations.canonicalChartData(shuffled.chart));
        Relations.Problems cicd = Relations.sameReport("cicd",
                Relations.canonicalCiCd(original.cicd), Relations.canonicalCiCd(shuffled.cicd));
        chart.checks += cicd.checks;
        chart.found.addAll(cicd.found);
        return chart;
    }

    @Test
    void w16_002_aFileSplitInTwoAddsUp() {
        SPLIT.end();
    }

    @Test
    void w16_003_percentilesAreInOrder() {
        ORDER.end();
    }

    @Test
    void w16_004_aChartsBinsSumToTheSampleCount() {
        BINS.end();
    }

    @Test
    void w16_005_aValueOnABinEdgeLandsInTheBinItStarts() {
        StringBuilder seen = new StringBuilder();
        for (int e = 0; e < ON_EDGE.length; e++) {
            seen.append(e == 0 ? "" : ", ").append(GeneratedResultsFile.BIN_EDGES[e]).append(" ms: ").append(ON_EDGE[e]);
        }
        System.out.println("W16-005 samples exactly on an edge: " + seen);
        for (int e = 0; e < ON_EDGE.length; e++) {
            assertTrue(ON_EDGE[e] >= 100, "too few samples exactly on the " + GeneratedResultsFile.BIN_EDGES[e]
                    + " ms edge to judge it: " + ON_EDGE[e]);
        }
        EDGES.end();
    }

    private static boolean batched(GeneratedResultsFile file) {
        return file.shape == GeneratedResultsFile.Shape.BATCHED;
    }

    // ================================================================ planted faults

    /** A file of each shape, for the planted faults. */
    private static GeneratedResultsFile ofShape(GeneratedResultsFile.Shape shape) {
        for (int n = 0; ; n++) {
            GeneratedResultsFile f = GeneratedResultsFile.number(n);
            if (f.shape == shape && f.rows.size() > 100) {
                return f;
            }
        }
    }

    @Test
    void plantedFault_w16_001_aP95MovedInTheShuffledReportIsSeen() throws IOException {
        GeneratedResultsFile file = ofShape(GeneratedResultsFile.Shape.TRANSACTIONS);
        Report original = report(file);
        Report shuffled = report(file.shuffled(new Random(1)));
        assertTrue(shuffleHolds(original, shuffled).ok(), "the unchanged shuffle holds");
        ObjectNode sampler = (ObjectNode) shuffled.chart.path("samplers").get(0);
        sampler.put("p95", sampler.path("p95").asLong() + 1);
        assertFalse(shuffleHolds(original, shuffled).ok(), "a p95 one millisecond off is a different report");
    }

    @Test
    void plantedFault_w16_002_aSampleDroppedFromOneHalfIsSeen() throws IOException {
        for (GeneratedResultsFile.Shape shape : GeneratedResultsFile.Shape.values()) {
            GeneratedResultsFile file = ofShape(shape);
            List<GeneratedResultsFile> halves = file.split(new Random(2));
            JsonNode whole = report(file).chart;
            JsonNode a = report(halves.get(0)).chart;
            assertTrue(Relations.splitAddsUp(whole, a, report(halves.get(1)).chart).ok(),
                    shape + ": the unchanged halves add up");
            List<GeneratedResultsFile.Row> rows = new ArrayList<>(halves.get(1).rows);
            // a request's row, so no transaction loses a child: the fault is one sample, nothing else
            for (int i = rows.size() - 1; i >= 0; i--) {
                if (!rows.get(i).transaction && !rows.get(i).child) {
                    rows.remove(i);
                    break;
                }
            }
            JsonNode lessOne = report(halves.get(1).with(rows)).chart;
            assertFalse(Relations.splitAddsUp(whole, a, lessOne).ok(), shape + ": a half one row short does not add up");
        }
    }

    @Test
    void plantedFault_w16_003_p95AndP99SwappedAreSeen() throws IOException {
        GeneratedResultsFile file = ofShape(GeneratedResultsFile.Shape.PLAIN);
        Report r = report(file);
        assertTrue(Relations.percentilesInOrder(r.chart, r.cicd, false).ok(), "the unchanged report is in order");
        for (JsonNode s : r.chart.path("samplers")) {
            if (s.path("p95").asLong() < s.path("p99").asLong()) {
                ObjectNode row = (ObjectNode) s;
                long p95 = row.path("p95").asLong();
                row.put("p95", row.path("p99").asLong());
                row.put("p99", p95);
                assertFalse(Relations.percentilesInOrder(r.chart, r.cicd, false).ok(), "p95 above p99 is out of order");
                return;
            }
        }
        fail("no sampler with p95 below p99 to swap: pick another file");
    }

    @Test
    void plantedFault_w16_003_aMeanAWholeMillisecondOverTheMaxIsSeenInABatchedFile() throws IOException {
        GeneratedResultsFile file = ofShape(GeneratedResultsFile.Shape.BATCHED);
        Report r = report(file);
        assertTrue(Relations.percentilesInOrder(r.chart, r.cicd, true).ok(), "the unchanged report is in order");
        ObjectNode row = (ObjectNode) r.chart.path("samplers").get(0);
        row.remove("exact");
        row.put("mean", row.path("max").asDouble() + 1);
        assertFalse(Relations.percentilesInOrder(r.chart, r.cicd, true).ok(),
                "JMeter's long division leaves a mean under a millisecond over the max, never a whole one");
    }

    @Test
    void plantedFault_w16_004_aBinCountRemovedIsSeen() throws IOException {
        GeneratedResultsFile file = ofShape(GeneratedResultsFile.Shape.BATCHED);
        Report r = report(file);
        assertTrue(Relations.binsSumToSamples(r.chart, file).ok(), "the unchanged report's bins sum");
        ArrayNode bins = (ArrayNode) r.chart.path("responseTimeDistribution").path("perSampler").elements().next();
        for (int b = 0; b < bins.size(); b++) {
            if (bins.get(b).asLong() > 0) {
                bins.set(b, MAPPER.getNodeFactory().numberNode(bins.get(b).asLong() - 1));
                assertFalse(Relations.binsSumToSamples(r.chart, file).ok(), "a bin one short no longer sums");
                return;
            }
        }
        fail("a sampler with no sample in any bin");
    }

    @Test
    void plantedFault_w16_005_aCountMovedAcrossAnEdgeIsSeen() throws IOException {
        GeneratedResultsFile file = ofShape(GeneratedResultsFile.Shape.PLAIN);
        Report r = report(file);
        long[] onEdge = new long[GeneratedResultsFile.BIN_EDGES.length];
        assertTrue(Relations.edgesLandWhereTheDocsSay(r.chart, file, onEdge).ok(), "the unchanged report's bins");
        // a sample of 50-100 counted in 0-50: the bin it ends, not the one it starts
        java.util.Iterator<JsonNode> each = r.chart.path("responseTimeDistribution").path("perSampler").elements();
        while (each.hasNext()) {
            ArrayNode bins = (ArrayNode) each.next();
            if (bins.get(1).asLong() > 0) {
                bins.set(1, MAPPER.getNodeFactory().numberNode(bins.get(1).asLong() - 1));
                bins.set(0, MAPPER.getNodeFactory().numberNode(bins.get(0).asLong() + 1));
                assertFalse(Relations.edgesLandWhereTheDocsSay(r.chart, file, onEdge).ok(),
                        "a 50-100 sample counted in 0-50 is in the wrong bin");
                // the sums still hold: only the edge check can see it
                assertTrue(Relations.binsSumToSamples(r.chart, file).found.stream()
                        .noneMatch(m -> m.contains("distribution bins sum")), "the bins still sum");
                return;
            }
        }
        fail("no sample in 50-100 to move");
    }

    @Test
    void theRelationsJudgeEveryShape() {
        int[] shapes = new int[GeneratedResultsFile.Shape.values().length];
        for (int n = 0; n < FILES; n++) {
            shapes[GeneratedResultsFile.number(n).shape.ordinal()]++;
        }
        for (GeneratedResultsFile.Shape s : GeneratedResultsFile.Shape.values()) {
            assertTrue(shapes[s.ordinal()] >= FILES / 4, s + ": only " + shapes[s.ordinal()] + " files");
        }
    }
}
