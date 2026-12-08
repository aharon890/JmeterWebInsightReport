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
        // G4's server asserts name client rules (requiresLoad 2, divideBy 3): with the two files read into one
        // document, the mapper finds what it found in one file.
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

    @Test
    void twoFilesDeclaringServerAssertsAreRefusedNamingBoth() throws IOException {
        File[] split = splitG4();
        AnnotationLoader.Result r = loader.read(G4, split[1]);
        assertNull(r.problem());
        String why = r.annotations().getServerMetrics().getUnreadable();
        assertNotNull(why, "WIR does not choose between two definitions");
        assertTrue(why.contains(G4.getPath()) && why.contains(split[1].getPath()), why);
        assertTrue(why.startsWith("two files declare server asserts"), why);
        assertFalse(r.annotations().getAssertions().isEmpty(), "the client side is judged as usual");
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
