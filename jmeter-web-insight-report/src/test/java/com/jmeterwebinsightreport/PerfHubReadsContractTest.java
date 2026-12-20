package com.jmeterwebinsightreport;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * M-ALL-AGREEMENT-01 of the master test plan: what perf hub reads from this plugin's machine-readable output, held on
 * this side.
 *
 * <p>{@code test-plans/contracts/perf-hub-reads.json} is a copy of perf hub's
 * {@code backend/src/test/resources/contracts/wir-report/fields.json}. It lists every field perf hub reads from the
 * report JSON and from {@code print-asserts}' answer, with its type and whether every example has it. perf hub holds its
 * copies of these goldens, and four answers of {@code print-asserts}, to the same file. This test holds the goldens
 * themselves ({@code test-plans/goldens/expected}, the baselines {@code run-goldens.sh} compares with) and a live
 * {@code print-asserts} answer over every asserts file of the goldens. So renaming or retyping a field perf hub reads
 * fails here, in the repository that renamed it, instead of reading as a quiet zero in perf hub ({@code path()} reads a
 * missing number as 0).
 *
 * <p>A field renamed on purpose: change perf hub's reader and both copies of the file together.
 */
class PerfHubReadsContractTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final File GOLDENS = new File("../test-plans/goldens");
    private static final File CONTRACT = new File("../test-plans/contracts/perf-hub-reads.json");

    private static String typeOf(JsonNode v) {
        if (v.isTextual()) return "string";
        if (v.isNumber()) return "number";
        if (v.isBoolean()) return "boolean";
        if (v.isArray()) return "array";
        if (v.isObject()) return "object";
        return "null";
    }

    private static JsonNode at(JsonNode node, String path) {
        JsonNode n = node;
        for (String part : path.split("\\.")) {
            n = n == null ? null : n.get(part);
        }
        return n;
    }

    /**
     * Each field of the list on one node: there when it always is, of its type wherever it is; each one seen is added to
     * {@code seen} as "section path".
     */
    private static void hold(JsonNode node, JsonNode list, String section, String where, boolean onTotal,
                             List<String> problems, Set<String> seen) {
        if (node == null) {
            problems.add(where + ": missing");
            return;
        }
        for (JsonNode field : list) {
            if (onTotal && field.path("samplersOnly").asBoolean(false)) continue;
            String path = field.get("path").asText();
            List<String> types = Arrays.asList(field.get("type").asText().split("\\|"));
            JsonNode v = at(node, path);
            if (v == null || v.isNull() && !types.contains("null")) {
                if (field.path("always").asBoolean(false)) problems.add(where + ": no " + path);
                continue;
            }
            seen.add(section + " " + path);
            if (!types.contains(typeOf(v))) {
                problems.add(where + ": " + path + " is " + typeOf(v) + ", not " + String.join(" or ", types));
            }
            if (field.has("value") && !field.get("value").asText().equals(v.asText())) {
                problems.add(where + ": " + path + " is '" + v.asText() + "', not '" + field.get("value").asText() + "'");
            }
            if (field.has("startsWith") && !v.asText().startsWith(field.get("startsWith").asText())) {
                problems.add(where + ": " + path + " is '" + v.asText() + "', a format perf hub does not read");
            }
        }
    }

    private static Iterable<JsonNode> each(JsonNode array) {
        return array != null && array.isArray() ? array : List.of();
    }

    /** Every field of a part of the list, as "section path". */
    private static Set<String> all(JsonNode sections) {
        Set<String> all = new TreeSet<>();
        sections.fields().forEachRemaining(s -> {
            if (s.getValue().isArray()) s.getValue().forEach(f -> all.add(s.getKey() + " " + f.get("path").asText()));
        });
        return all;
    }

    private static List<File> files(File dir, String regex) {
        File[] found = dir.listFiles((d, name) -> name.matches(regex));
        List<File> files = new ArrayList<>(found == null ? List.of() : Arrays.asList(found));
        files.sort(null);
        return files;
    }

    @Test
    void everyGoldenHasEveryFieldPerfHubReadsWithItsType() throws Exception {
        JsonNode report = JSON.readTree(CONTRACT).get("report");
        List<File> goldens = files(new File(GOLDENS, "expected"), "G\\d+\\.json");
        assertTrue(goldens.size() >= 33, "the goldens: " + goldens);
        List<String> problems = new ArrayList<>();
        Set<String> seen = new TreeSet<>();
        for (File f : goldens) {
            String name = f.getName();
            JsonNode golden = JSON.readTree(f);
            hold(golden, report.get("root"), "root", name, false, problems, seen);
            for (JsonNode row : each(golden.get("samplers"))) {
                hold(row, report.get("row"), "row", name + " row '" + row.path("name").asText() + "'", false, problems,
                        seen);
            }
            hold(golden.get("total"), report.get("row"), "row", name + " total", true, problems, seen);
            for (JsonNode a : each(golden.get("assertions"))) {
                hold(a, report.get("clientAssert"), "clientAssert", name + " assert '" + a.path("id").asText() + "'",
                        false, problems, seen);
            }
            for (JsonNode s : each(golden.get("serverAsserts"))) {
                hold(s, report.get("serverAssert"), "serverAssert",
                        name + " server assert '" + s.path("id").asText() + "'", false, problems, seen);
            }
        }
        assertEquals(List.of(), problems);
        Set<String> missing = all(report);
        missing.removeAll(seen);
        assertEquals(Set.of(), missing, "read by perf hub, written in no golden: renamed, or no golden covers it");
    }

    private static JsonNode printAsserts(String option, File file) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int code = PrintAsserts.run(new String[] {option, file.getPath()}, new PrintStream(out, true),
                new PrintStream(err, true));
        assertEquals(0, code, file.getName() + ": " + new String(err.toByteArray(), StandardCharsets.UTF_8));
        return JSON.readTree(new String(out.toByteArray(), StandardCharsets.UTF_8));
    }

    @Test
    void printAssertsAnswersWithEveryFieldPerfHubReadsOverTheGoldensAssertsFiles() throws Exception {
        JsonNode fields = JSON.readTree(CONTRACT).get("printAsserts");
        List<File> clientFiles = files(GOLDENS, "(gate|verdict)-.*\\.json");
        clientFiles.removeIf(f -> f.getName().endsWith(".server.json"));
        List<File> serverFiles = files(GOLDENS, ".*\\.server\\.json");
        assertTrue(clientFiles.size() >= 25 && !serverFiles.isEmpty(), clientFiles + " " + serverFiles);
        List<String> problems = new ArrayList<>();
        Set<String> seen = new TreeSet<>();
        int entries = 0;
        for (String asked : List.of("client", "server")) {
            for (File f : asked.equals("client") ? clientFiles : serverFiles) {
                JsonNode answer = printAsserts(asked.equals("client") ? "--annotations" : "--serverasserts", f);
                hold(answer, fields.get("root"), "root", f.getName(), false, problems, seen);
                JsonNode input = answer.path("inputs").path(0);
                if (!input.has(asked)) problems.add(f.getName() + ": no " + asked + " part");
                for (String side : List.of("client", "server")) {
                    JsonNode part = input.get(side);
                    if (part == null) continue;
                    String where = f.getName() + " " + side;
                    hold(part, fields.get("part"), "part", where, false, problems, seen);
                    String list = fields.get(side + "List").asText();
                    if (!part.path(list).isArray()) {
                        problems.add(where + ": no " + list);
                        continue;
                    }
                    for (JsonNode e : part.get(list)) {
                        entries++;
                        hold(e, fields.get(side + "Entry"), side + "Entry", where + " '" + e.path("id").asText() + "'",
                                false, problems, seen);
                    }
                }
            }
        }
        assertEquals(List.of(), problems);
        assertTrue(entries > 50, entries + " entries");
        Set<String> missing = all(fields);
        missing.removeAll(seen);
        assertEquals(Set.of(), missing, "read by perf hub, written in no answer: renamed, or no golden covers it");
    }
}
