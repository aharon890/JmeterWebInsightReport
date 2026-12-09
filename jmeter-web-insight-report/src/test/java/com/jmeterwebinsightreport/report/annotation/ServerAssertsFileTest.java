package com.jmeterwebinsightreport.report.annotation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Spec 005: the server asserts in a file of their own ({@code webinsight.report.serverasserts}), read beside the
 * annotations file into one document, so everything downstream judges it exactly as one file. A server file that
 * cannot be used costs the server side only, and says which file and why (User Story 2).
 */
class ServerAssertsFileTest {

    private static final File G4 = new File("../test-plans/goldens/gate-server.json");
    private static final ObjectMapper JSON = AnnotationLoader.newObjectMapper();

    @TempDir
    Path work;

    private final AnnotationLoader loader = new AnnotationLoader();

    private File write(String name, String text) throws IOException {
        File f = work.resolve(name).toFile();
        Files.write(f.toPath(), text.getBytes(StandardCharsets.UTF_8));
        return f;
    }

    /** G4's file split in two: everything but serverMetrics, and a document holding only serverMetrics. */
    private File[] splitG4() throws IOException {
        ObjectNode whole = (ObjectNode) JSON.readTree(G4);
        ObjectNode client = whole.deepCopy();
        JsonNode block = client.remove("serverMetrics");
        ObjectNode server = JSON.createObjectNode();
        server.set("serverMetrics", block);
        return new File[] {
                write("client.json", JSON.writeValueAsString(client)),
                write("server.json", JSON.writeValueAsString(server))};
    }

    private static String serialized(ReportAnnotations a) throws IOException {
        return JSON.writeValueAsString(a);
    }

    @Test
    void twoFilesReadAsTheOneFileTheyWereSplitFrom() throws IOException {
        File[] split = splitG4();
        AnnotationLoader.Result one = loader.read(G4);
        AnnotationLoader.Result two = loader.read(split[0], split[1]);

        assertNull(two.problem());
        assertTrue(two.warnings().isEmpty(), two.warnings().toString());
        assertNull(two.annotations().getServerMetrics().getUnreadable());
        assertEquals(serialized(one.annotations()), serialized(two.annotations()),
                "the document judged from two files is the one judged from the file they were split from");
    }

    @Test
    void theCrossFileLinksMapAsTheyDoInOneFile() throws IOException {
        // G4's server asserts state their own load (requiresLoad, C5): with the two files read into one document,
        // the mapper finds what it found in one file.
        File[] split = splitG4();
        ServerMetricsMapper.Result one = new ServerMetricsMapper().map(loader.read(G4).annotations().getServerMetrics());
        ServerMetricsMapper.Result two = new ServerMetricsMapper().map(
                loader.read(split[0], split[1]).annotations().getServerMetrics());
        assertEquals(describe(one), describe(two));
    }

    private static String describe(ServerMetricsMapper.Result r) {
        StringBuilder sb = new StringBuilder();
        for (com.jmeterwebinsightreport.core.assertion.AssertionValidator.Finding f : r.findings()) {
            sb.append(f.describe()).append('\n');
        }
        return sb.toString();
    }

    @Test
    void noServerFileIsTodaysRead() throws IOException {
        AnnotationLoader.Result one = loader.read(G4);
        AnnotationLoader.Result same = loader.read(G4, null);
        assertEquals(serialized(one.annotations()), serialized(same.annotations()));
        assertNull(same.problem());
    }

    @Test
    void aServerFileWithNoAnnotationsFileIsTheWholeDocument() throws IOException {
        File[] split = splitG4();
        AnnotationLoader.Result r = loader.read(null, split[1]);
        assertNull(r.problem());
        assertTrue(r.annotations().getAssertions().isEmpty());
        assertNotNull(r.annotations().getServerMetrics());
        assertNull(r.annotations().getServerMetrics().getUnreadable());
        assertFalse(r.annotations().getServerMetrics().getAsserts().isEmpty());
    }

    @Test
    void aMissingServerFileIsAServerProblemNamingItAsGiven() throws IOException {
        File[] split = splitG4();
        File missing = new File("no-such-dir/server.json");
        AnnotationLoader.Result r = loader.read(split[0], missing);

        assertNull(r.problem(), "the client side is not refused");
        assertFalse(r.annotations().getAssertions().isEmpty(), "the client asserts are read as usual");
        String why = r.annotations().getServerMetrics().getUnreadable();
        assertNotNull(why);
        assertTrue(why.startsWith("the server asserts file does not exist: " + missing.getPath()), why);
        assertFalse(why.contains(missing.getAbsolutePath()), "no local path the file did not give: " + why);
    }

    @Test
    void aServerFileThatIsNotJsonIsAServerProblem() throws IOException {
        File[] split = splitG4();
        File broken = write("broken.json", "{\"serverMetrics\": {");
        AnnotationLoader.Result r = loader.read(split[0], broken);
        assertNull(r.problem());
        String why = r.annotations().getServerMetrics().getUnreadable();
        assertTrue(why.startsWith("the server asserts file could not be read: " + broken.getPath() + " — "), why);
        assertFalse(r.annotations().getAssertions().isEmpty());
    }

    @Test
    void aServerFileThatIsNotAnObjectIsAServerProblem() throws IOException {
        File list = write("list.json", "[]");
        String why = loader.read(null, list).annotations().getServerMetrics().getUnreadable();
        assertTrue(why.startsWith("the server asserts file " + list.getPath() + " is not a JSON object"), why);
    }

    @Test
    void aServerFileWithNoBlockIsAServerProblem() throws IOException {
        File empty = write("empty.json", "{\"$schema\": \"x\"}");
        String why = loader.read(null, empty).annotations().getServerMetrics().getUnreadable();
        assertTrue(why.startsWith("the server asserts file " + empty.getPath() + " has no serverMetrics block"), why);
    }

    @Test
    void aBlockThatDoesNotBindIsCarriedVerbatimAsAServerProblem() throws IOException {
        File[] split = splitG4();
        File shape = write("shape.json", "{\"serverMetrics\": {\"asserts\": {}, \"components\": {}}}");
        AnnotationLoader.Result r = loader.read(split[0], shape);
        assertNull(r.problem());
        ServerMetricsJson block = r.annotations().getServerMetrics();
        String why = block.getUnreadable();
        assertTrue(why.startsWith("the serverMetrics block in the server asserts file " + shape.getPath()
                + " could not be read — "), why);
        assertTrue(block.getUnknownKeys().containsKey("asserts"), "the block's keys ride verbatim for the page");
        assertFalse(r.annotations().getAssertions().isEmpty());
    }

    /** G4's client part with an old serverMetrics block of its own left in: one custom component, one assert. */
    private File strayClient() throws IOException {
        ObjectNode client = (ObjectNode) JSON.readTree(splitG4()[0]);
        client.set("serverMetrics", JSON.readTree("{\"components\": {\"old\": {\"type\": \"custom\"}},"
                + " \"asserts\": [{\"id\": \"stray-assert\", \"component\": \"old\", \"query\": \"up\","
                + " \"fail\": {\"lt\": 1}}]}"));
        return write("client-with-old-block.json", JSON.writeValueAsString(client));
    }

    /**
     * The owner, 2026-12-09 (perf hub's A29, A22: client and server managed apart): with a server asserts file named, a
     * serverMetrics block left in the annotations file is not read, and a warning names it. The server side is judged
     * from its own file only. Spec 005 had refused both ("WIR does not choose between two definitions").
     */
    @Test
    void aServerBlockLeftInTheClientFileIsNotReadWhenAServerFileIsNamed() throws IOException {
        File[] split = splitG4();
        File stray = strayClient();
        AnnotationLoader.Result r = loader.read(stray, split[1]);

        assertNull(r.problem(), "the client side is judged as usual");
        assertFalse(r.annotations().getAssertions().isEmpty());
        ServerMetricsJson block = r.annotations().getServerMetrics();
        assertNull(block.getUnreadable(), "the server side is judged, from the server file");
        assertEquals(JSON.writeValueAsString(loader.read(split[0], split[1]).annotations().getServerMetrics()),
                JSON.writeValueAsString(block), "judged as if the old block were not there");
        assertEquals(1, r.warnings().size(), r.warnings().toString());
        String warning = r.warnings().get(0);
        assertTrue(warning.startsWith("the annotations file " + stray.getPath() + " has a serverMetrics block"), warning);
        assertTrue(warning.contains(split[1].getPath()) && warning.contains("not read"), warning);

        AssertsFiles files = r.annotations().assertsFiles();
        assertNull(files.serverSaveRefusal(), "the page holds everything the server file declares, so it saves it");
        String keep = files.annotationsSaveRefusal();
        assertNotNull(keep, "saving the annotations file from here would drop a block the page never held");
        assertTrue(keep.contains(stray.getName()) && keep.contains("serverMetrics") && keep.contains(split[1].getName()),
                keep);
    }

    @Test
    void aServerBlockLeftInTheClientFileNeverStandsInForTheServerFile() throws IOException {
        File stray = strayClient();
        File broken = write("broken-server.json", "{\"serverMetrics\": {");
        String missing = loader.read(stray, new File("no-such-dir/server.json")).annotations().getServerMetrics()
                .getUnreadable();
        String unreadable = loader.read(stray, broken).annotations().getServerMetrics().getUnreadable();
        assertTrue(missing != null && missing.startsWith("the server asserts file does not exist"), missing);
        assertTrue(unreadable != null && unreadable.startsWith("the server asserts file could not be read"), unreadable);
    }

    @Test
    void anEmptyBlockInTheAnnotationsFileDeclaresNothing() throws IOException {
        File[] split = splitG4();
        File clientWithEmpty = write("client-empty-block.json", "{\"assertions\": [], \"serverMetrics\": {}}");
        AnnotationLoader.Result r = loader.read(clientWithEmpty, split[1]);
        assertNull(r.annotations().getServerMetrics().getUnreadable());
        assertFalse(r.annotations().getServerMetrics().getAsserts().isEmpty());
    }

    @Test
    void otherKeysInTheServerFileAreNotReadAndAreNamed() throws IOException {
        File[] split = splitG4();
        ObjectNode server = (ObjectNode) JSON.readTree(split[1]);
        server.put("$schema", "x");
        server.put("version", "1.0");
        server.put("_comment", "kept quiet");
        server.putArray("assertions").addObject().put("id", "client-rule-in-the-wrong-file");
        server.put("testNotes", "notes");
        File mixed = write("mixed.json", JSON.writeValueAsString(server));

        AnnotationLoader.Result r = loader.read(split[0], mixed);
        assertNull(r.annotations().getServerMetrics().getUnreadable());
        assertEquals(1, r.warnings().size(), r.warnings().toString());
        String warning = r.warnings().get(0);
        assertTrue(warning.contains("assertions") && warning.contains("testNotes"), warning);
        assertFalse(warning.contains("$schema") || warning.contains("_comment") || warning.contains("version"),
                warning);
        for (ReportAnnotations.AssertionConfig a : r.annotations().getAssertions()) {
            assertNotEquals("client-rule-in-the-wrong-file", a.getId(), "a client rule is read from its own file only");
        }
    }

    /**
     * Every combination at once (perf hub's A22, 2026-12-09: "management of both is completely separated so it will not
     * affect each other for any reason"): each side's file is none, good, missing or broken, and what one side reads,
     * its rules or its block and its problem word for word, is the same whatever the other side's file is. The client
     * file has a fifth state, "old block": good, with a serverMetrics block left in it (A29). With no server file named
     * that block is the one file's server side, as it always was; with one named it is not read.
     */
    @Test
    void eachSideReadsTheSameWhateverTheOtherSidesFileIs() throws IOException {
        File[] split = splitG4();
        File oldBlock = strayClient();
        File brokenClient = write("broken-client.json", "{\"assertions\": [");
        File brokenServer = write("broken-server.json", "{\"serverMetrics\": {");
        String[] states = {"none", "good", "missing", "broken"};
        String[] clientStates = {"none", "good", "missing", "broken", "old block"};
        java.util.Map<String, String> clientSides = new java.util.HashMap<>();
        java.util.Map<String, String> serverSides = new java.util.HashMap<>();
        for (String c : clientStates) {
            for (String s : states) {
                File client = switch (c) {
                    case "none" -> null;
                    case "good" -> split[0];
                    case "old block" -> oldBlock;
                    case "missing" -> new File("no-such-dir/client.json");
                    default -> brokenClient;
                };
                File server = switch (s) {
                    case "none" -> null;
                    case "good" -> split[1];
                    case "missing" -> new File("no-such-dir/server.json");
                    default -> brokenServer;
                };
                AnnotationLoader.Result r = loader.read(client, server);
                String where = "client file " + c + ", server file " + s;

                int rules = r.annotations().getAssertions().size();
                String clientSide = rules + " rules; problem: " + r.problem();
                switch (c) {
                    case "good", "old block" -> assertTrue(rules > 0 && r.problem() == null, where + ": " + clientSide);
                    case "none" -> assertTrue(rules == 0 && r.problem() == null, where + ": " + clientSide);
                    case "missing" -> assertTrue(r.problem() != null
                            && r.problem().startsWith("the annotations file does not exist"), where + ": " + clientSide);
                    default -> assertTrue(r.problem() != null && rules == 0, where + ": " + clientSide);
                }
                assertEquals(clientSides.computeIfAbsent(c, k -> clientSide), clientSide,
                        "the client side must not depend on the server file (" + where + ")");

                ServerMetricsJson block = r.annotations().getServerMetrics();
                String why = block == null ? null : block.getUnreadable();
                int asserts = block == null || why != null || block.getAsserts() == null ? 0 : block.getAsserts().size();
                String serverSide = asserts + " asserts; problem: " + why;
                if (c.equals("old block") && s.equals("none")) {
                    assertTrue(asserts == 1 && why == null, "one file, its own block judged: " + serverSide);
                    continue;
                }
                switch (s) {
                    case "good" -> assertTrue(asserts > 0 && why == null, where + ": " + serverSide);
                    case "none" -> assertTrue(asserts == 0 && why == null, where + ": " + serverSide);
                    case "missing" -> assertTrue(why != null
                            && why.startsWith("the server asserts file does not exist"), where + ": " + serverSide);
                    default -> assertTrue(why != null
                            && why.startsWith("the server asserts file could not be read"), where + ": " + serverSide);
                }

                assertEquals(serverSides.computeIfAbsent(s, k -> serverSide), serverSide,
                        "the server side must not depend on the client file (" + where + ")");
            }
        }
    }

    @Test
    void anUnreadableAnnotationsFileDoesNotCostTheServerSide() throws IOException {
        File[] split = splitG4();
        File brokenClient = write("broken-client.json", "{\"assertions\": [");
        AnnotationLoader.Result r = loader.read(brokenClient, split[1]);
        assertNotNull(r.problem(), "the client side says what is wrong with its file");
        assertNotNull(r.annotations().getServerMetrics());
        assertNull(r.annotations().getServerMetrics().getUnreadable(), "the server file is read and judged (C2)");
        assertFalse(r.annotations().getServerMetrics().getAsserts().isEmpty());
    }
}
