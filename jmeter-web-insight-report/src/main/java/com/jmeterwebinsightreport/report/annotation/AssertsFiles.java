package com.jmeterwebinsightreport.report.annotation;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The two files a run read its asserts from (spec 005, iteration 1b): what the page needs so each tab saves its own
 * file. Present only when a server asserts file was given ({@code webinsight.report.serverasserts}); a one-file run
 * has none, and its page saves the one combined file exactly as before.
 *
 * <p>Files are named by their bare name ({@link java.io.File#getName()}), never by a folder: the page is published, and
 * a report names no local path. The server file's own top-level keys (everything beside its {@code serverMetrics}
 * block, {@code $schema} and {@code _comment} included) ride verbatim, so the Server tab's Download writes them back.
 */
public final class AssertsFiles {

    private final String annotationsFile;
    private final String serverAssertsFile;
    private final Map<String, Object> serverFileKeys;
    private final String serverSaveRefusal;
    private final String annotationsSaveRefusal;

    /**
     * @param annotationsFile        the annotations file's bare name, or null when the run named none
     * @param serverAssertsFile      the server asserts file's bare name
     * @param serverFileKeys         the server file's top-level keys beside {@code serverMetrics}, in the file's order
     * @param serverSaveRefusal      why the page must not save the server file, or null
     * @param annotationsSaveRefusal why the page must not save the annotations file, or null
     */
    public AssertsFiles(String annotationsFile, String serverAssertsFile, Map<String, Object> serverFileKeys,
                        String serverSaveRefusal, String annotationsSaveRefusal) {
        this.annotationsFile = annotationsFile;
        this.serverAssertsFile = serverAssertsFile;
        this.serverFileKeys = Collections.unmodifiableMap(new LinkedHashMap<>(
                serverFileKeys == null ? Collections.<String, Object>emptyMap() : serverFileKeys));
        this.serverSaveRefusal = serverSaveRefusal;
        this.annotationsSaveRefusal = annotationsSaveRefusal;
    }

    public String annotationsFile() { return annotationsFile; }

    public String serverAssertsFile() { return serverAssertsFile; }

    public Map<String, Object> serverFileKeys() { return serverFileKeys; }

    public String serverSaveRefusal() { return serverSaveRefusal; }

    public String annotationsSaveRefusal() { return annotationsSaveRefusal; }

    /** What the page receives as {@code chartData.assertsFiles}: every key, null where there is nothing. */
    public Map<String, Object> toPayload() {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("annotationsFile", annotationsFile);
        payload.put("serverAssertsFile", serverAssertsFile);
        payload.put("serverFileKeys", serverFileKeys);
        payload.put("serverSaveRefusal", serverSaveRefusal);
        payload.put("annotationsSaveRefusal", annotationsSaveRefusal);
        return payload;
    }
}
