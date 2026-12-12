package com.jmeterwebinsightreport.report.annotation;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Spec 005, iteration 1b: what the page is told about a run that read its asserts from two files, so the Asserts tab
 * saves the client file and the Server tab the server file. Bare names only (a report names no local path), the
 * server file's own keys verbatim, and a refusal wherever a Download would replace a file with something the page never
 * saw.
 */
class AssertsFilesTest {

    @TempDir
    Path work;

    private final AnnotationLoader loader = new AnnotationLoader();

    private File write(String name, String text) throws IOException {
        File f = work.resolve(name).toFile();
        Files.write(f.toPath(), text.getBytes(StandardCharsets.UTF_8));
        return f;
    }

    private File client() throws IOException {
        return write("checkout.json", "{\"assertions\":[]}");
    }

    private AssertsFiles read(File annotations, File server) {
        return loader.read(annotations, server).annotations().assertsFiles();
    }

    @Test
    void aOneFileRunTellsThePageNothingNew() throws IOException {
        File one = write("report-annotations.json", "{\"assertions\":[],\"serverMetrics\":{}}");
        assertNull(loader.read(one).annotations().assertsFiles());
        assertNull(loader.read(one, null).annotations().assertsFiles(),
                "with no server asserts file the page saves the one combined file, as before");
    }

    @Test
    void bothFilesAreNamedByTheirBareNameEvenWhenGivenAsAbsolutePaths() throws IOException {
        File server = write("checkout-server.json", "{\"serverMetrics\":{}}");
        AssertsFiles files = read(client().getAbsoluteFile(), server.getAbsoluteFile());

        assertEquals("checkout.json", files.annotationsFile());
        assertEquals("checkout-server.json", files.serverAssertsFile());
        for (Object value : files.toPayload().values()) {
            String text = String.valueOf(value);
            assertFalse(text.contains(work.toString()) || text.contains(work.getFileName().toString()),
                    "the page is published, and names no local folder: " + text);
        }
    }

    @Test
    void theServerFilesOwnKeysRideVerbatimInTheFilesOrder() throws IOException {
        File server = write("server.json", "{\"_comment\":\"kafka budgets\",\"$schema\":\"x.json\","
                + "\"serverMetrics\":{},\"version\":\"1.0\",\"owner\":{\"team\":\"perf\",\"n\":[1,2]}}");
        AssertsFiles files = read(client(), server);

        Map<String, Object> keys = files.serverFileKeys();
        assertEquals(Arrays.asList("_comment", "$schema", "version", "owner"), new ArrayList<>(keys.keySet()),
                "every key beside serverMetrics, in the file's order: a Download writes them back");
        assertEquals("kafka budgets", keys.get("_comment"));
        assertEquals("{team=perf, n=[1, 2]}", String.valueOf(keys.get("owner")),
                "a key the run does not read still rides, whole");
        assertNull(files.serverSaveRefusal());
        assertNull(files.annotationsSaveRefusal());
    }

    @Test
    void aMissingServerFileCanBeStartedFromThePage() throws IOException {
        AssertsFiles files = read(client(), work.resolve("new-server.json").toFile());
        assertEquals("new-server.json", files.serverAssertsFile());
        assertTrue(files.serverFileKeys().isEmpty());
        assertNull(files.serverSaveRefusal(), "nothing on disk to lose: this is how a server file is started");
        assertNull(files.annotationsSaveRefusal());
    }

    @Test
    void aServerFileWithNoBlockCanBeSaved() throws IOException {
        AssertsFiles files = read(client(), write("server.json", "{\"_comment\":\"to do\"}"));
        assertNull(files.serverSaveRefusal());
        assertEquals("to do", files.serverFileKeys().get("_comment"));
    }

    @Test
    void aBlockThatDoesNotBindCanBeSavedBecauseThePageHoldsItVerbatim() throws IOException {
        AssertsFiles files = read(client(), write("server.json", "{\"serverMetrics\":{\"asserts\":{}}}"));
        assertNull(files.serverSaveRefusal());
    }

    @Test
    void aServerFileThatIsNotJsonTurnsTheServerDownloadOff() throws IOException {
        AssertsFiles files = read(client(), write("server.json", "{\"serverMetrics\": {"));
        assertNotNull(files.serverSaveRefusal());
        assertTrue(files.serverSaveRefusal().contains("could not read the server asserts file server.json"),
                files.serverSaveRefusal());
        assertNull(files.annotationsSaveRefusal(), "the client file is the client's: its Download is unaffected");
    }

    @Test
    void aServerFileThatIsNotAnObjectTurnsTheServerDownloadOff() throws IOException {
        AssertsFiles files = read(client(), write("server.json", "[1, 2]"));
        assertNotNull(files.serverSaveRefusal());
        assertNull(files.annotationsSaveRefusal());
    }

    @Test
    void aServerBlockLeftInTheAnnotationsFileTurnsOnlyItsDownloadOff() throws IOException {
        // A29 (2026-12-09): the server file wins, so the page holds everything it declares and saves it; the
        // annotations file's own old block was not read, and a client Download would drop it.
        File annotations = write("checkout.json", "{\"assertions\":[],\"serverMetrics\":{\"components\":"
                + "{\"db\":{\"type\":\"custom\"}}}}");
        AssertsFiles files = read(annotations, write("checkout-server.json", "{\"serverMetrics\":{}}"));

        assertNull(files.serverSaveRefusal(), "the server file is the server's: its Download is unaffected");
        assertNotNull(files.annotationsSaveRefusal(),
                "a client Download would drop the annotations file's own block, which this page never held");
        assertTrue(files.annotationsSaveRefusal().startsWith("The annotations file checkout.json still holds a"
                + " serverMetrics block, which this run did not read: the server asserts file checkout-server.json"
                + " is given."), files.annotationsSaveRefusal());
    }

    @Test
    void theOldBlockSentenceSaysWhichFileToFixWhenBothShareAName() throws IOException {
        // perf hub's layout: annotations/<plan>.json beside server-metrics/<plan>.json. The page names a file by its
        // bare name only, so "remove it from petstore-browse.json" named both files (run 1050, 2026-12-09).
        Files.createDirectories(work.resolve("annotations"));
        Files.createDirectories(work.resolve("server-metrics"));
        File annotations = write("annotations/petstore-browse.json", "{\"assertions\":[],\"serverMetrics\":"
                + "{\"components\":{\"db\":{\"type\":\"custom\"}}}}");
        AssertsFiles files = read(annotations, write("server-metrics/petstore-browse.json", "{\"serverMetrics\":{}}"));

        String refusal = files.annotationsSaveRefusal();
        assertNotNull(refusal);
        assertTrue(refusal.endsWith("so remove the block from the annotations file by hand and build the report"
                + " again."), refusal);
    }

    @Test
    void aRunWithNoAnnotationsFileNamesNone() throws IOException {
        AssertsFiles files = read(null, write("server.json", "{\"serverMetrics\":{}}"));
        assertNull(files.annotationsFile());
        assertEquals("server.json", files.serverAssertsFile());
    }

    @Test
    void thePagePayloadCarriesEveryKeyNullWhereThereIsNothing() throws IOException {
        Map<String, Object> payload = read(client(), write("server.json", "{\"serverMetrics\":{}}")).toPayload();
        assertEquals(Arrays.asList("annotationsFile", "serverAssertsFile", "serverFileKeys", "serverSaveRefusal",
                "annotationsSaveRefusal"), new ArrayList<>(payload.keySet()));
        assertTrue(payload.containsKey("serverSaveRefusal"));
        assertNull(payload.get("serverSaveRefusal"));
    }

    @Test
    void theDocumentWrittenFromTheModelNeverCarriesTheFilesRecord() throws IOException {
        // Not part of the file: no bean accessor, so Jackson never writes it into a saved document or the schema.
        ReportAnnotations a = loader.read(client(), write("server.json", "{\"serverMetrics\":{}}")).annotations();
        assertNotNull(a.assertsFiles());
        String json = AnnotationLoader.newObjectMapper().writeValueAsString(a);
        assertFalse(json.contains("assertsFiles") || json.contains("serverFileKeys"), json);
    }
}
