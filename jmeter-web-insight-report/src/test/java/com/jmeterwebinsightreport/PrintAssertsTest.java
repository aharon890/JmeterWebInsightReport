package com.jmeterwebinsightreport;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code print-asserts} (spec 006, iteration 3, A2): a runner's current asserts as JSON on stdout, read the way a run
 * reads them, in the report JSON's key names. perf hub calls it at sync and compares what it prints with each run's
 * JSON, so the two must spell every key and number alike: {@link #everyEntryIsTheRunJsonsEntryOverTheGoldens} holds
 * that over the goldens' own inputs and expected JSON.
 */
class PrintAssertsTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final File GOLDENS = new File("../test-plans/goldens");

    @TempDir
    Path dir;

    /** One call: its exit code, stdout and stderr. */
    private static final class Printed {
        final int code;
        final String out;
        final String err;

        Printed(int code, String out, String err) {
            this.code = code;
            this.out = out;
            this.err = err;
        }

        JsonNode json() throws Exception {
            return JSON.readTree(out);
        }
    }

    private static Printed print(String... args) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int code = PrintAsserts.run(args, new PrintStream(out, true), new PrintStream(err, true));
        return new Printed(code, new String(out.toByteArray(), StandardCharsets.UTF_8),
                new String(err.toByteArray(), StandardCharsets.UTF_8));
    }

    private File file(String name, String text) throws Exception {
        Path p = dir.resolve(name);
        Files.write(p, text.getBytes(StandardCharsets.UTF_8));
        return p.toFile();
    }

    private static JsonNode entry(JsonNode array, String id) {
        for (JsonNode n : array) {
            if (id.equals(n.path("id").asText())) {
                return n;
            }
        }
        throw new AssertionError("no entry " + id + " in " + array);
    }

    private static List<String> keys(JsonNode node) {
        List<String> keys = new ArrayList<>();
        node.fieldNames().forEachRemaining(keys::add);
        return keys;
    }

    private static final String CLIENT = "{\"assertions\":["
            + "{\"id\":\"checkout-p95\",\"description\":\"budget\",\"target\":{\"sampler\":\"POST /checkout\"},"
            + "\"metric\":\"p95\",\"warn\":{\"gt\":300},\"fail\":{\"gt\":600}},"
            + "{\"target\":{\"sampler\":\"GET /search\"},\"metric\":\"mean\",\"fail\":{\"gt\":200}},"
            + "{\"id\":\"load:message-sends-per-second\",\"target\":{\"sampler\":\"POST message\"},"
            + "\"metric\":\"throughput\",\"warn\":{\"lt\":0.95},\"fail\":{\"lt\":0.8}},"
            + "{\"id\":\"parked\",\"target\":{\"sampler\":\"GET /a\"},\"metric\":\"p95\",\"fail\":{\"gt\":1},"
            + "\"enabled\":false},"
            + "{\"id\":\"typo\",\"target\":{\"sampler\":\"GET /a\"},\"metric\":\"p95x\",\"fail\":{\"gt\":1}}"
            + "]}";

    private static final String SERVER = "{\"$schema\":\"x\",\"serverMetrics\":{"
            + "\"components\":{\"kafka\":{\"type\":\"custom\",\"description\":\"Kafka\"}},"
            + "\"asserts\":["
            + "{\"id\":\"lag\",\"component\":\"kafka\",\"query\":\"sum(lag)\",\"unit\":\"msgs\","
            + "\"reduce\":{\"kind\":\"max\"},\"warn\":{\"gt\":640},\"fail\":{\"gt\":800}},"
            + "{\"component\":\"kafka\",\"query\":\"up\",\"reduce\":{\"kind\":\"min\"},\"fail\":{\"lt\":1}},"
            + "{\"id\":\"off\",\"component\":\"kafka\",\"query\":\"up\",\"reduce\":{\"kind\":\"min\"},"
            + "\"fail\":{\"lt\":1},\"enabled\":false},"
            + "{\"id\":\"nowhere\",\"component\":\"zookeeper\",\"query\":\"up\",\"reduce\":{\"kind\":\"min\"},"
            + "\"fail\":{\"lt\":1}}"
            + "]}}";

    // ------------------------------------------------------------------------------------------- the document

    @Test
    void onePairPrintsOneInputWithBothSidesInTheRunJsonsWords() throws Exception {
        File client = file("client.json", CLIENT);
        File server = file("server.json", SERVER);
        Printed p = print("--annotations", client.getPath(), "--serverasserts", server.getPath());
        assertEquals(0, p.code, p.err);
        JsonNode doc = p.json();
        assertEquals(Arrays.asList("type", "formatVersion", "producer", "inputs"), keys(doc));
        assertEquals("asserts", doc.path("type").asText());
        assertEquals("1.0", doc.path("formatVersion").asText());
        assertEquals("jmeter-web-insight-report", doc.path("producer").path("name").asText());
        assertFalse(doc.path("producer").path("version").asText().isEmpty());
        assertEquals(1, doc.path("inputs").size());

        JsonNode input = doc.path("inputs").get(0);
        assertEquals(Arrays.asList("annotationsFile", "serverAssertsFile", "problem", "assertions", "serverAsserts",
                "findings"), keys(input));
        assertEquals(client.getPath(), input.path("annotationsFile").asText(), "the path as given");
        assertEquals(server.getPath(), input.path("serverAssertsFile").asText());
        assertTrue(input.path("problem").isNull());

        JsonNode checkout = entry(input.path("assertions"), "checkout-p95");
        assertEquals(Arrays.asList("id", "idDerived", "description", "target", "targetKind", "metric", "unit",
                "enabled", "warn", "fail", "criteria"), keys(checkout));
        assertFalse(checkout.path("idDerived").asBoolean());
        assertEquals("POST /checkout", checkout.path("target").asText());
        assertEquals("sampler", checkout.path("targetKind").asText());
        assertEquals("ms", checkout.path("unit").asText());
        assertTrue(checkout.path("enabled").asBoolean());
        assertEquals(300.0, checkout.path("warn").path("gt").asDouble(), 0.0);
        assertTrue(checkout.path("fail").path("gt").isDouble(), "a band is a double, as in the run's JSON");
        assertEquals("warn > 300 ms · fail > 600 ms", checkout.path("criteria").asText());

        JsonNode lag = entry(input.path("serverAsserts"), "lag");
        assertEquals(Arrays.asList("id", "idDerived", "component", "query", "unit", "reduce", "across", "enabled",
                "warn", "fail", "criteria"), keys(lag));
        assertEquals("kafka", lag.path("component").asText());
        assertEquals("max", lag.path("reduce").path("kind").asText());
        assertEquals("warn > 640 msgs · fail > 800 msgs", lag.path("criteria").asText());
        assertTrue(p.out.endsWith("}\n"), "one document, LF");
        assertFalse(p.out.contains("\r"));
    }

    @Test
    void aDerivedIdIsTheOneARunDerivesAndSaysSo() throws Exception {
        Printed p = print("--annotations", file("c.json", CLIENT).getPath(),
                "--serverasserts", file("s.json", SERVER).getPath());
        JsonNode input = p.json().path("inputs").get(0);
        JsonNode search = input.path("assertions").get(1);
        assertTrue(search.path("idDerived").asBoolean());
        assertEquals("get-search-mean", search.path("id").asText());
        JsonNode up = input.path("serverAsserts").get(1);
        assertTrue(up.path("idDerived").asBoolean());
        assertEquals("kafka-up", up.path("id").asText());
    }

    @Test
    void whatTheFileMakesUnjudgeableSaysSoInTheRunsWords() throws Exception {
        Printed p = print("--annotations", file("c.json", CLIENT).getPath(),
                "--serverasserts", file("s.json", SERVER).getPath());
        JsonNode input = p.json().path("inputs").get(0);
        JsonNode parked = entry(input.path("assertions"), "parked");
        assertFalse(parked.path("enabled").asBoolean());
        assertEquals("DISABLED", parked.path("notJudged").asText());
        assertEquals("was parked with enabled: false", parked.path("reason").asText());
        JsonNode typo = entry(input.path("assertions"), "typo");
        assertEquals("INVALID_RULE", typo.path("notJudged").asText());
        assertTrue(typo.path("reason").asText().startsWith("unknown metric 'p95x'"), typo.toString());
        assertEquals("", typo.path("unit").asText());
        assertEquals("fail > 1", typo.path("criteria").asText());
        assertFalse(entry(input.path("assertions"), "checkout-p95").has("notJudged"));

        assertEquals("DISABLED", entry(input.path("serverAsserts"), "off").path("notJudged").asText());
        JsonNode nowhere = entry(input.path("serverAsserts"), "nowhere");
        assertEquals("INVALID_RULE", nowhere.path("notJudged").asText());
        assertTrue(nowhere.path("reason").asText().contains("zookeeper"), nowhere.toString());

        boolean typoFound = false;
        for (JsonNode f : input.path("findings")) {
            assertEquals(Arrays.asList("severity", "ruleId", "message"), keys(f));
            typoFound |= "typo".equals(f.path("ruleId").asText()) && "error".equals(f.path("severity").asText());
        }
        assertTrue(typoFound, "the run's findings, in its words: " + input.path("findings"));
    }

    @Test
    void manyInputsInOneCallEachAsTheCommandLinePairsThem() throws Exception {
        File client = file("c.json", CLIENT);
        File server = file("s.json", SERVER);
        File combined = file("both.json", "{\"assertions\":[{\"id\":\"a\",\"target\":{\"scope\":\"overall\"},"
                + "\"metric\":\"errorRate\",\"fail\":{\"gt\":0}}],"
                + SERVER.substring(SERVER.indexOf("\"serverMetrics\""), SERVER.length()));
        // combined alone; client joined by server; then a server file with no open client file
        Printed p = print("--annotations", combined.getPath(),
                "--annotations", client.getPath(), "--serverasserts", server.getPath(),
                "--serverasserts", server.getPath());
        assertEquals(0, p.code, p.err);
        JsonNode inputs = p.json().path("inputs");
        assertEquals(3, inputs.size());
        // One combined file: its own block is its server asserts.
        assertEquals(combined.getPath(), inputs.get(0).path("annotationsFile").asText());
        assertFalse(inputs.get(0).has("serverAssertsFile"), "absent, never null");
        assertEquals("fail > 0 %", inputs.get(0).path("assertions").get(0).path("criteria").asText());
        assertEquals(4, inputs.get(0).path("serverAsserts").size());
        assertEquals(client.getPath(), inputs.get(1).path("annotationsFile").asText());
        assertEquals(server.getPath(), inputs.get(1).path("serverAssertsFile").asText());
        assertEquals(5, inputs.get(1).path("assertions").size());
        assertEquals(4, inputs.get(1).path("serverAsserts").size());
        // A --serverasserts with no open client file is an input on its own.
        assertFalse(inputs.get(2).has("annotationsFile"));
        assertEquals(server.getPath(), inputs.get(2).path("serverAssertsFile").asText());
        assertEquals(0, inputs.get(2).path("assertions").size());
        assertEquals(4, inputs.get(2).path("serverAsserts").size());
    }

    @Test
    void aFileThatCannotBeReadCostsItsOwnSideOnly() throws Exception {
        File client = file("c.json", CLIENT);
        File broken = file("s.json", "{ not json");
        Printed p = print("--annotations", client.getPath(), "--serverasserts", broken.getPath());
        assertEquals(0, p.code, "printed, whatever the files held: " + p.err);
        JsonNode input = p.json().path("inputs").get(0);
        assertTrue(input.path("problem").asText().startsWith("the server asserts file could not be read: "
                + broken.getPath()), input.path("problem").asText());
        assertEquals(5, input.path("assertions").size(), "the client file still prints");
        assertEquals(0, input.path("serverAsserts").size());

        Printed missing = print("--annotations", new File(dir.toFile(), "nope.json").getPath(),
                "--serverasserts", file("s2.json", SERVER).getPath());
        JsonNode pair = missing.json().path("inputs").get(0);
        assertTrue(pair.path("problem").asText().startsWith("the annotations file does not exist"), pair.toString());
        assertEquals(4, pair.path("serverAsserts").size(), "the server file still prints");
    }

    /**
     * C5: a server file states its own load, so it prints the same alone as beside a client file: the condition as
     * written, and the old string naming a client rule refused in its sentence whether or not the client file
     * declares that rule.
     */
    @Test
    void aLoadConditionPrintsAsWrittenAndTheOldStringFormIsRefusedAloneOrPaired() throws Exception {
        File client = file("c.json", CLIENT);
        File server = file("s.json", "{\"serverMetrics\":{\"components\":{\"kafka\":{\"type\":\"custom\"}},"
                + "\"asserts\":["
                + "{\"id\":\"lag\",\"component\":\"kafka\",\"query\":\"lag\",\"reduce\":{\"kind\":\"max\"},"
                + "\"fail\":{\"gt\":1},\"requiresLoad\":{\"target\":{\"sampler\":\"POST message\"},\"metric\":\"throughput\","
                + "\"gte\":0.8}},"
                + "{\"id\":\"old\",\"component\":\"kafka\",\"query\":\"lag\",\"reduce\":{\"kind\":\"max\"},"
                + "\"fail\":{\"gt\":1},\"requiresLoad\":\"load:message-sends-per-second\"}]}}");
        JsonNode paired = print("--annotations", client.getPath(), "--serverasserts", server.getPath())
                .json().path("inputs").get(0);
        JsonNode alone = print("--serverasserts", server.getPath()).json().path("inputs").get(0);
        assertEquals(paired.path("serverAsserts"), alone.path("serverAsserts"), "the server file reads the same alone");
        JsonNode lag = entry(alone.path("serverAsserts"), "lag");
        assertFalse(lag.has("notJudged"), lag.toString());
        assertEquals("{\"target\":{\"sampler\":\"POST message\"},\"metric\":\"throughput\",\"gte\":0.8}",
                lag.path("requiresLoad").toString());
        JsonNode old = entry(alone.path("serverAsserts"), "old");
        assertEquals("INVALID_RULE", old.path("notJudged").asText());
        assertEquals("requiresLoad now states the load itself: {\"target\": {…}, \"metric\": \"throughput\", \"gte\": …}; "
                + "it no longer names a client rule", old.path("reason").asText(), old.toString());
    }

    // ------------------------------------------------------------------------------------------- the contract

    /**
     * The promise perf hub relies on: for the goldens' own inputs, every entry print-asserts writes is the expected
     * JSON's entry for that assert in id, bands, criteria and what it judges - key for key and number for number.
     * It fails if either writer moves.
     */
    @Test
    void everyEntryIsTheRunJsonsEntryOverTheGoldens() throws Exception {
        String[][] cases = {
                {"G2", "gate-mixed.json", null},
                {"G3", "gate-broken.json", null},
                {"G4", "gate-server.json", null},
                {"G9", "gate-digits.json", null},
                {"G11", "gate-catalogue.json", null},
                {"G12", "../server-metrics/e26-server.json", null},
                {"G14", "gate-server.client.json", "gate-server.server.json"},
        };
        int compared = 0;
        for (String[] c : cases) {
            List<String> args = new ArrayList<>(Arrays.asList("--annotations", new File(GOLDENS, c[1]).getPath()));
            if (c[2] != null) {
                args.add("--serverasserts");
                args.add(new File(GOLDENS, c[2]).getPath());
            }
            Printed p = print(args.toArray(new String[0]));
            assertEquals(0, p.code, c[0] + ": " + p.err);
            JsonNode input = p.json().path("inputs").get(0);
            JsonNode expected = JSON.readTree(new File(GOLDENS, "expected/" + c[0] + ".json"));
            compared += sameEntries(c[0] + " client", input.path("assertions"), expected.path("assertions"),
                    Arrays.asList("id", "description", "target", "targetKind", "metric", "unit", "warn", "fail",
                            "criteria"));
            if (expected.has("serverAsserts")) {
                compared += sameEntries(c[0] + " server", input.path("serverAsserts"), expected.path("serverAsserts"),
                        Arrays.asList("id", "description", "component", "metric", "query", "unit", "reduce", "across",
                                "requiresLoad", "warn", "fail", "criteria"));
            }
        }
        assertTrue(compared > 60, "compared " + compared + " entries");
    }

    /**
     * Each printed entry against the run's entry of the same id and occurrence: the listed keys equal (absent on both
     * or the same JSON value), a DISABLED run entry printed enabled: false, and a printed refusal the run's own.
     */
    private static int sameEntries(String what, JsonNode printed, JsonNode run, List<String> keys) {
        assertEquals(run.size(), printed.size(), what + ": one entry per assert");
        for (int i = 0; i < run.size(); i++) {
            JsonNode r = run.get(i);
            JsonNode p = printed.get(i);
            for (String k : keys) {
                assertEquals(r.get(k), p.get(k), what + " " + r.path("id").asText() + "." + k);
            }
            boolean disabled = "DISABLED".equals(r.path("notJudged").asText());
            assertEquals(!disabled, p.path("enabled").asBoolean(), what + " " + r.path("id").asText() + ".enabled");
            if (p.has("notJudged")) {
                assertEquals(r.path("notJudged").asText(), p.path("notJudged").asText(),
                        what + " " + r.path("id").asText() + ".notJudged");
                assertEquals(r.path("reason").asText(), p.path("reason").asText(),
                        what + " " + r.path("id").asText() + ".reason");
            }
            if (disabled || "INVALID_RULE".equals(r.path("notJudged").asText()) && !runTimeOnly(r)) {
                assertNotNull(p.get("notJudged"), what + " " + r.path("id").asText() + " is unjudgeable from the file");
            }
        }
        return run.size();
    }

    /** The INVALID_RULE reasons only a run can give: the payload, the samplers it ran. */
    private static boolean runTimeOnly(JsonNode runEntry) {
        String reason = runEntry.path("reason").asText();
        return reason.startsWith("no series was collected") || reason.startsWith("reduce.over sustainedFor")
                || reason.contains("which matched");
    }

    // ------------------------------------------------------------------------------------------- the command

    @Test
    void usageFaultsExitOneAndPrintNothingOnStdout() {
        for (String[] args : new String[][] {
                {}, {"--annotations"}, {"--nope", "x"}, {"stray.json"}, {"--annotations", "a.json", "extra"}}) {
            Printed p = print(args);
            assertEquals(1, p.code, Arrays.toString(args));
            assertEquals("", p.out, "nothing on stdout: " + Arrays.toString(args));
            assertTrue(p.err.startsWith("print-asserts: "), p.err);
            assertTrue(p.err.contains(PrintAsserts.USAGE), p.err);
        }
    }

    @Test
    void helpExitsZeroForPerfHubsProbeAndStatesTheExitCodes() {
        Printed p = print("--help");
        assertEquals(0, p.code);
        assertTrue(p.out.contains(PrintAsserts.USAGE), p.out);
        assertTrue(p.out.contains("Exit codes: 0 when the JSON was printed, whatever the files held; 1 when"),
                p.out);
        assertEquals(0, print("-h").code);
    }

    /** stdout is the JSON and nothing else: whatever the readers log goes to stderr. */
    @Test
    void stdoutHoldsTheJsonAloneWhileTheReadersLog() throws Exception {
        PrintStream real = System.out;
        ByteArrayOutputStream stray = new ByteArrayOutputStream();
        System.setOut(new PrintStream(stray, true));
        try {
            Printed p = print("--annotations", file("c.json", CLIENT).getPath());
            assertEquals(0, p.code);
            JSON.readTree(p.out);
            assertEquals("", new String(stray.toByteArray(), StandardCharsets.UTF_8),
                    "nothing reached System.out while reading");
        } finally {
            System.setOut(real);
        }
    }
}
