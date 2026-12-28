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
 * that over the goldens' own inputs and expected JSON. Since iteration 14 (D1, format 2.0) each input answers in a
 * client part and a server part that share nothing.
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
        assertEquals("2.0", doc.path("formatVersion").asText());
        assertEquals("jmeter-web-insight-report", doc.path("producer").path("name").asText());
        assertFalse(doc.path("producer").path("version").asText().isEmpty());
        assertEquals(1, doc.path("inputs").size());

        JsonNode input = doc.path("inputs").get(0);
        assertEquals(Arrays.asList("client", "server"), keys(input));
        assertEquals(Arrays.asList("file", "problem", "assertions", "findings"), keys(input.path("client")));
        assertEquals(Arrays.asList("file", "problem", "serverAsserts", "findings"), keys(input.path("server")));
        assertEquals(client.getPath(), input.path("client").path("file").asText(), "the path as given");
        assertEquals(server.getPath(), input.path("server").path("file").asText());
        assertTrue(input.path("client").path("problem").isNull());
        assertTrue(input.path("server").path("problem").isNull());

        JsonNode checkout = entry(input.path("client").path("assertions"), "checkout-p95");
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

        JsonNode lag = entry(input.path("server").path("serverAsserts"), "lag");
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
        JsonNode search = input.path("client").path("assertions").get(1);
        assertTrue(search.path("idDerived").asBoolean());
        assertEquals("get-search-mean", search.path("id").asText());
        JsonNode up = input.path("server").path("serverAsserts").get(1);
        assertTrue(up.path("idDerived").asBoolean());
        assertEquals("kafka-up", up.path("id").asText());
    }

    @Test
    void whatTheFileMakesUnjudgeableSaysSoInTheRunsWords() throws Exception {
        Printed p = print("--annotations", file("c.json", CLIENT).getPath(),
                "--serverasserts", file("s.json", SERVER).getPath());
        JsonNode input = p.json().path("inputs").get(0);
        JsonNode client = input.path("client");
        JsonNode server = input.path("server");
        JsonNode parked = entry(client.path("assertions"), "parked");
        assertFalse(parked.path("enabled").asBoolean());
        assertEquals("DISABLED", parked.path("notJudged").asText());
        assertEquals("was parked with enabled: false", parked.path("reason").asText());
        JsonNode typo = entry(client.path("assertions"), "typo");
        assertEquals("INVALID_RULE", typo.path("notJudged").asText());
        assertTrue(typo.path("reason").asText().startsWith("unknown metric 'p95x'"), typo.toString());
        assertEquals("", typo.path("unit").asText());
        assertEquals("fail > 1", typo.path("criteria").asText());
        assertFalse(entry(client.path("assertions"), "checkout-p95").has("notJudged"));

        assertEquals("DISABLED", entry(server.path("serverAsserts"), "off").path("notJudged").asText());
        JsonNode nowhere = entry(server.path("serverAsserts"), "nowhere");
        assertEquals("INVALID_RULE", nowhere.path("notJudged").asText());
        assertTrue(nowhere.path("reason").asText().contains("zookeeper"), nowhere.toString());

        boolean typoFound = false;
        for (JsonNode part : new JsonNode[] {client, server}) {
            for (JsonNode f : part.path("findings")) {
                assertEquals(Arrays.asList("severity", "ruleId", "message"), keys(f));
            }
        }
        for (JsonNode f : client.path("findings")) {
            typoFound |= "typo".equals(f.path("ruleId").asText()) && "error".equals(f.path("severity").asText());
        }
        assertTrue(typoFound, "the run's findings, in its words: " + client.path("findings"));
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
        // One combined file: its own block is its server asserts, and the server part names that file.
        assertEquals(combined.getPath(), inputs.get(0).path("client").path("file").asText());
        assertEquals(combined.getPath(), inputs.get(0).path("server").path("file").asText());
        assertEquals("fail > 0 %", inputs.get(0).path("client").path("assertions").get(0).path("criteria").asText());
        assertEquals(4, inputs.get(0).path("server").path("serverAsserts").size());
        assertEquals(client.getPath(), inputs.get(1).path("client").path("file").asText());
        assertEquals(server.getPath(), inputs.get(1).path("server").path("file").asText());
        assertEquals(5, inputs.get(1).path("client").path("assertions").size());
        assertEquals(4, inputs.get(1).path("server").path("serverAsserts").size());
        // A --serverasserts with no open client file is an input on its own: no client part, absent, never empty.
        assertEquals(Arrays.asList("server"), keys(inputs.get(2)));
        assertEquals(server.getPath(), inputs.get(2).path("server").path("file").asText());
        assertEquals(4, inputs.get(2).path("server").path("serverAsserts").size());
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
        assertEquals(paired.path("server").path("serverAsserts"), alone.path("server").path("serverAsserts"),
                "the server file reads the same alone");
        JsonNode lag = entry(alone.path("server").path("serverAsserts"), "lag");
        assertFalse(lag.has("notJudged"), lag.toString());
        assertEquals("{\"target\":{\"sampler\":\"POST message\"},\"metric\":\"throughput\",\"gte\":0.8}",
                lag.path("requiresLoad").toString());
        JsonNode old = entry(alone.path("server").path("serverAsserts"), "old");
        assertEquals("INVALID_RULE", old.path("notJudged").asText());
        assertEquals("requiresLoad now states the load itself: {\"target\": {…}, \"metric\": \"throughput\", \"gte\": …}; "
                + "it no longer names a client rule", old.path("reason").asText(), old.toString());
    }

    // ------------------------------------------------------------------------------- iteration 14: two parts (D1)

    /** The input's one input, by index. */
    private static JsonNode input(Printed p, int i) throws Exception {
        assertEquals(0, p.code, p.err);
        return p.json().path("inputs").get(i);
    }

    private static List<String> messages(JsonNode findings) {
        List<String> m = new ArrayList<>();
        for (JsonNode f : findings) {
            m.add(f.path("ruleId").asText() + ": " + f.path("message").asText());
        }
        return m;
    }

    /** A client file holding an old serverMetrics block whose shape does not bind ("asserts" must be a list). */
    private static final String CLIENT_WITH_BROKEN_OLD_BLOCK =
            CLIENT.substring(0, CLIENT.length() - 1) + ",\"serverMetrics\":{\"asserts\":{}}}";

    /** A client file holding an old serverMetrics block that binds: SERVER's own block. */
    private static final String CLIENT_WITH_OLD_BLOCK = CLIENT.substring(0, CLIENT.length() - 1) + ","
            + SERVER.substring(SERVER.indexOf("\"serverMetrics\""), SERVER.length() - 1) + "}";

    @Test
    void aClientFileAloneAnswersInTheClientPartOnly() throws Exception {
        File client = file("c.json", CLIENT);
        Printed p = print("--annotations", client.getPath());
        assertEquals("2.0", p.json().path("formatVersion").asText());
        JsonNode in = input(p, 0);
        assertEquals(Arrays.asList("client"), keys(in), "no server part: not asked, nothing of it in the file");
        JsonNode part = in.path("client");
        assertEquals(Arrays.asList("file", "problem", "assertions", "findings"), keys(part));
        assertEquals(client.getPath(), part.path("file").asText(), "the path as given");
        assertTrue(part.path("problem").isNull());
        assertEquals(5, part.path("assertions").size());
    }

    @Test
    void aServerFileAloneAnswersInTheServerPartOnly() throws Exception {
        File server = file("s.json", SERVER);
        JsonNode in = input(print("--serverasserts", server.getPath()), 0);
        assertEquals(Arrays.asList("server"), keys(in));
        JsonNode part = in.path("server");
        assertEquals(Arrays.asList("file", "problem", "serverAsserts", "findings"), keys(part));
        assertEquals(server.getPath(), part.path("file").asText());
        assertTrue(part.path("problem").isNull());
        assertEquals(4, part.path("serverAsserts").size());
    }

    @Test
    void aPairAnswersInBothPartsClientFirst() throws Exception {
        File client = file("c.json", CLIENT);
        File server = file("s.json", SERVER);
        JsonNode in = input(print("--annotations", client.getPath(), "--serverasserts", server.getPath()), 0);
        assertEquals(Arrays.asList("client", "server"), keys(in));
        assertEquals(client.getPath(), in.path("client").path("file").asText());
        assertEquals(server.getPath(), in.path("server").path("file").asText());
        assertEquals(5, in.path("client").path("assertions").size());
        assertEquals(4, in.path("server").path("serverAsserts").size());
    }

    @Test
    void aBrokenFileMarksItsOwnPartOnlyEitherWay() throws Exception {
        File good = file("c.json", CLIENT);
        File goodServer = file("s.json", SERVER);
        File brokenServer = file("bs.json", "{ not json");
        File brokenClient = file("bc.json", "{ not json");

        JsonNode a = input(print("--annotations", good.getPath(), "--serverasserts", brokenServer.getPath()), 0);
        assertTrue(a.path("client").path("problem").isNull(), "the client part is clean: " + a.path("client"));
        assertEquals(5, a.path("client").path("assertions").size());
        assertTrue(a.path("server").path("problem").asText().startsWith("the server asserts file could not be read: "
                + brokenServer.getPath()), a.path("server").toString());
        assertEquals(0, a.path("server").path("serverAsserts").size());

        JsonNode b = input(print("--annotations", brokenClient.getPath(), "--serverasserts", goodServer.getPath()), 0);
        assertTrue(b.path("client").path("problem").asText().startsWith("the annotations file could not be read: "
                + brokenClient.getPath()), b.path("client").toString());
        assertEquals(0, b.path("client").path("assertions").size());
        assertTrue(b.path("server").path("problem").isNull(), "the server part is clean: " + b.path("server"));
        assertEquals(4, b.path("server").path("serverAsserts").size());

        JsonNode c = input(print("--annotations", new File(dir.toFile(), "nope.json").getPath(),
                "--serverasserts", goodServer.getPath()), 0);
        assertTrue(c.path("client").path("problem").asText().startsWith("the annotations file does not exist"),
                c.toString());
        assertTrue(c.path("server").path("problem").isNull());
        assertEquals(4, c.path("server").path("serverAsserts").size());
    }

    @Test
    void aCombinedFileAloneAnswersInBothPartsTheServerPartNamingIt() throws Exception {
        File combined = file("both.json", CLIENT_WITH_OLD_BLOCK);
        JsonNode in = input(print("--annotations", combined.getPath()), 0);
        assertEquals(Arrays.asList("client", "server"), keys(in));
        assertEquals(combined.getPath(), in.path("server").path("file").asText(), "the file the block came from");
        assertTrue(in.path("server").path("problem").isNull());
        assertEquals(4, in.path("server").path("serverAsserts").size());
        assertEquals(5, in.path("client").path("assertions").size());

        // An empty block declares nothing (the loader's rule): no server part
        File empty = file("empty.json", CLIENT.substring(0, CLIENT.length() - 1) + ",\"serverMetrics\":{}}");
        assertEquals(Arrays.asList("client"), keys(input(print("--annotations", empty.getPath()), 0)));
    }

    /** The corner perf hub met (review D1): an old, broken block left in a client file never marks the client side. */
    @Test
    void aBrokenOldBlockInAClientFileIsTheServerPartsProblemAndTheClientPartStaysClean() throws Exception {
        File client = file("c.json", CLIENT_WITH_BROKEN_OLD_BLOCK);
        JsonNode in = input(print("--annotations", client.getPath()), 0);
        assertEquals(Arrays.asList("client", "server"), keys(in));
        JsonNode clientPart = in.path("client");
        assertTrue(clientPart.path("problem").isNull(), "the client part is clean: " + clientPart.path("problem"));
        assertEquals(5, clientPart.path("assertions").size());
        for (String m : messages(clientPart.path("findings"))) {
            assertFalse(m.contains("serverMetrics"), "a server matter in the client part: " + m);
        }
        JsonNode serverPart = in.path("server");
        assertEquals(client.getPath(), serverPart.path("file").asText());
        assertTrue(serverPart.path("problem").asText().startsWith("the serverMetrics block could not be read"),
                serverPart.path("problem").asText());
        assertEquals(0, serverPart.path("serverAsserts").size());
    }

    /** A29: beside a named server file the old block is not read; its warning is the server part's, never the client's. */
    @Test
    void anOldBlockBesideAServerFileIsWarnedAboutInTheServerPartOnly() throws Exception {
        for (String held : new String[] {CLIENT_WITH_OLD_BLOCK, CLIENT_WITH_BROKEN_OLD_BLOCK}) {
            File client = file("c.json", held);
            File server = file("s.json", SERVER);
            JsonNode in = input(print("--annotations", client.getPath(), "--serverasserts", server.getPath()), 0);
            JsonNode clientPart = in.path("client");
            assertTrue(clientPart.path("problem").isNull(), held + ": " + clientPart.path("problem"));
            for (String m : messages(clientPart.path("findings"))) {
                assertFalse(m.contains("serverMetrics"), "a server matter in the client part: " + m);
            }
            JsonNode serverPart = in.path("server");
            assertEquals(server.getPath(), serverPart.path("file").asText(), "the server file wins");
            assertTrue(serverPart.path("problem").isNull(), serverPart.path("problem").asText());
            assertEquals(4, serverPart.path("serverAsserts").size());
            boolean warned = false;
            for (JsonNode f : serverPart.path("findings")) {
                warned |= "warning".equalsIgnoreCase(f.path("severity").asText())
                        && f.path("message").asText().contains("has a serverMetrics block")
                        && f.path("message").asText().contains("the block is not read");
            }
            assertTrue(warned, "the loader's warning is a server finding: " + messages(serverPart.path("findings")));
        }
    }

    @Test
    void noFindingCrossesToTheOtherPart() throws Exception {
        // CLIENT's "typo" is a client ERROR finding; SERVER's "nowhere" a server one
        JsonNode in = input(print("--annotations", file("c.json", CLIENT).getPath(),
                "--serverasserts", file("s.json", SERVER).getPath()), 0);
        List<String> client = messages(in.path("client").path("findings"));
        List<String> server = messages(in.path("server").path("findings"));
        assertTrue(client.stream().anyMatch(m -> m.startsWith("typo: ")), client.toString());
        assertTrue(server.stream().anyMatch(m -> m.contains("zookeeper")), server.toString());
        assertFalse(client.stream().anyMatch(m -> m.contains("zookeeper")), client.toString());
        assertFalse(server.stream().anyMatch(m -> m.startsWith("typo: ")), server.toString());
    }

    @Test
    void aClientFileThatCannotBeReadAloneHasNoServerPart() throws Exception {
        for (File f : new File[] {file("bc.json", "{ not json"), new File(dir.toFile(), "nope.json")}) {
            JsonNode in = input(print("--annotations", f.getPath()), 0);
            assertEquals(Arrays.asList("client"), keys(in), "nothing of the server side was asked or can be known");
            assertFalse(in.path("client").path("problem").isNull());
        }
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
                {"G34", "gate-thin-metrics.json", null},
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
            assertEquals(expected.has("serverAsserts"), input.has("server"),
                    c[0] + ": a server part exactly when the run judged server asserts: " + keys(input));
            compared += sameEntries(c[0] + " client", input.path("client").path("assertions"), expected.path("assertions"),
                    Arrays.asList("id", "description", "target", "targetKind", "metric", "unit", "warn", "fail",
                            "criteria"));
            if (expected.has("serverAsserts")) {
                compared += sameEntries(c[0] + " server", input.path("server").path("serverAsserts"),
                        expected.path("serverAsserts"),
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
                assertEquals(r.path("notJudgedGroup").asText(), p.path("notJudgedGroup").asText(),
                        what + " " + r.path("id").asText() + ".notJudgedGroup");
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

    /** F-869: as wir-collect says it, the place of a word that no option takes, and never the word. */
    @Test
    void aWordWhereNoneBelongsIsNeverRepeated() {
        String[][] typed = {
                {"after --annotations", "--annotations", "my", "stray-word"},
                {"after --serverasserts", "--annotations", "a.json", "--serverasserts", "my", "stray-word"},
                {"at the start", "stray-word"},
        };
        Printed oneWord = print("--annotations=stray-word");
        assertTrue(oneWord.err.startsWith("print-asserts: unknown option --annotations=..." + System.lineSeparator()), oneWord.err);
        for (String[] line : typed) {
            Printed p = print(Arrays.copyOfRange(line, 1, line.length));
            assertEquals(1, p.code);
            assertTrue(p.err.startsWith("print-asserts: unexpected argument " + line[0]
                    + ": every file follows --annotations or --serverasserts, and a path with a blank in it goes in quotes"), p.err);
            assertFalse(p.err.contains("stray-word"), p.err);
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
