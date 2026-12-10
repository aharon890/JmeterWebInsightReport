package com.jmeterwebinsightreport.report.annotation;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.deser.std.StdScalarDeserializer;
import com.fasterxml.jackson.databind.deser.std.StringDeserializer;
import com.fasterxml.jackson.databind.module.SimpleModule;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Loads user-defined annotations from a companion JSON file
 * for display on report charts and the Notes tab.
 *
 * <h2>A failure here is not a quiet one</h2>
 *
 * <p>Two paths through this class used to end in {@code log.warn} and an empty document: a
 * configured file that does not exist, and one that could not be parsed. Both mean the gate a
 * tester configured did not run, and neither reached a single artifact — not the CI/CD JSON,
 * not the HTML, not the JUnit XML. The report said {@code assertsEvaluated: false}, which is
 * what a run with no annotations at all says, so a typo'd path and a deliberate no-gate run
 * were indistinguishable everywhere except a log file.
 *
 * <p>{@link Result} carries the problem out instead. It becomes a finding, which is already
 * wired to every one of those surfaces, and {@link Result#unusable} says whether the run should
 * be treated as failed.
 */
public class AnnotationLoader {

    /**
     * What was loaded, and what went wrong loading it.
     *
     * <p>{@code unusable} is deliberately narrower than "there were findings": a file with one
     * bad rule among nine is usable and its findings are advisory. A file that is missing or
     * unparseable produced NO rules at all, and the run is gating on nothing.
     */
    public static final class Result {
        private final ReportAnnotations annotations;
        private final String problem;
        private final List<String> warnings;

        Result(ReportAnnotations annotations, String problem) {
            this(annotations, problem, Collections.<String>emptyList());
        }

        Result(ReportAnnotations annotations, String problem, List<String> warnings) {
            this.annotations = annotations;
            this.problem = problem;
            this.warnings = Collections.unmodifiableList(new ArrayList<>(warnings));
        }

        /** What was read and set aside without stopping anything, each already logged as a warning. */
        public List<String> warnings() { return warnings; }

        public ReportAnnotations annotations() { return annotations; }

        /** One sentence naming the file and what is wrong with it, or {@code null}. */
        public String problem() { return problem; }

        /** True when a file was configured and nothing could be read from it. */
        public boolean unusable() { return problem != null; }
    }

    private static final Logger log = LoggerFactory.getLogger(AnnotationLoader.class);
    private final ObjectMapper objectMapper;

    public AnnotationLoader() {
        this.objectMapper = newObjectMapper();
    }

    /**
     * The mapper an annotations file is read with — here, and by every test that claims to read a
     * file "as the run does" (the parity suites).
     *
     * <p>One rule beyond Jackson's defaults: a NUMBER written where the model takes text — a
     * {@code source}, a {@code gate}, a target's {@code scope} — is read as its VALUE, written as
     * {@link ServerMetricsMapper#numberText} writes it, not as its literal. Jackson kept the
     * literal ({@code "2.0"} for {@code 2.0}, {@code "1e-7"} for {@code 1e-7}); the page reads the
     * same file through JSON.parse, which keeps only the value, so a source written {@code 2.0}
     * was one source to the run and another to the board (review follow-up to M7d X). report.js
     * reads such a field through {@code WIR.javaText.text}, by the same rule.
     *
     * <p>And a file is ONE JSON value. Jackson stops after the first root value unless told
     * otherwise, so {@code cat a.json b.json} — or a {@code >>} append, or a stray closing brace
     * left by a bad merge — loaded {@code a.json} and dropped the rest in silence: the second
     * document's rules never gated, and the run exited 0 under {@code failonassert} while the
     * page, reading the same file through JSON.parse, refused it (SF4). Trailing content is now
     * the parse failure it is, "the annotations file could not be read", and {@code failonerror}
     * applies.
     */
    public static ObjectMapper newObjectMapper() {
        ObjectMapper mapper = new ObjectMapper();
        mapper.configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
        mapper.enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
        SimpleModule text = new SimpleModule("wir-annotations-text");
        text.addDeserializer(String.class, new NumberAsValueText());
        mapper.registerModule(text);
        return mapper;
    }

    /** A text field: a number by its value (numberText), anything else as Jackson reads text. */
    private static final class NumberAsValueText extends StdScalarDeserializer<String> {
        private static final long serialVersionUID = 1L;

        NumberAsValueText() {
            super(String.class);
        }

        @Override
        public String deserialize(JsonParser p, DeserializationContext ctxt) throws IOException {
            if (p.hasToken(JsonToken.VALUE_NUMBER_INT) || p.hasToken(JsonToken.VALUE_NUMBER_FLOAT)) {
                return ServerMetricsMapper.numberText(p.getNumberValue());
            }
            return StringDeserializer.instance.deserialize(p, ctxt);
        }
    }

    /**
     * Load annotations from the given JSON file.
     *
     * @param annotationFile path to the report-annotations.json file
     * @return parsed annotations, or empty annotations if file doesn't exist or fails
     */
    public ReportAnnotations load(File annotationFile) {
        return read(annotationFile).annotations();
    }

    /**
     * Load, and say what went wrong rather than only logging it.
     *
     * @param annotationFile path to the report-annotations.json file, or null when none was
     *        configured and auto-detection found none
     */
    public Result read(File annotationFile) {
        if (annotationFile == null) {
            // Auto-detection looked and found nothing. Ordinary, and not worth a warning —
            // but it must still name where it looked, because the old message ("No annotation
            // file found") did not, so even -Lcom.jmeterwebinsightreport=DEBUG could not tell
            // you which directory was searched.
            log.debug("No annotations file configured or auto-detected; "
                    + "using empty annotations (no assertions, no markers, no notes)");
            return new Result(new ReportAnnotations(), null);
        }
        if (!annotationFile.exists()) {
            // A non-null file that does not exist can only have come from
            // -Jwebinsight.report.annotations: both auto-detection sites set the field ONLY
            // after exists() returns true. So this is an operator typo, and staying quiet
            // about it silently disables the gate — no rule is declared, the CI/CD
            // JSON reports UNKNOWN, and the JUnit XML reports every sampler as passing. That
            // is precisely the failure the baseline-JTL warning in WebInsightReportGenerator
            // was added to prevent; this is the same mistake in the other file.
            String problem = "the annotations file does not exist: "
                    + annotationFile.getAbsolutePath()
                    + " — nothing was declared, so nothing was judged";
            log.error("{}", problem);
            return new Result(new ReportAnnotations(), problem);
        }

        try {
            log.info("Loading annotations from: {}", annotationFile.getAbsolutePath());
            ReportAnnotations annotations =
                    objectMapper.readValue(annotationFile, ReportAnnotations.class);
            // A legacy loadValidity block becomes an ordinary assertions[] entry here, so a
            // caller that only reads the document sees the same shape the gate will judge.
            // Idempotent; GateEvaluation calls it again because that is the one place a run is
            // judged and nothing may reach the evaluator unmigrated.
            annotations.migrateLegacyBlocks();
            return new Result(annotations, null);
        } catch (Exception e) {
            // Only the serverMetrics block may be what does not bind ("asserts": {}). The server
            // tab is a bonus on the client report, so a shape fault there must not cost the client
            // rules: read the rest of the file without the block and carry the block as one
            // server-side problem.
            Result isolated = readWithoutServerBlock(annotationFile, e);
            if (isolated != null) {
                return isolated;
            }
            // A parse failure is louder than a missing file, not quieter: the tester wrote the
            // file, so they believe the gate is running. The message keeps the parser's own
            // text because it names the line and column, which is the only actionable part — but
            // not Jackson's "[Source: (File)<absolute path>]", which would publish a local path in
            // the report. The path is named as it was given, and in full in jmeter.log.
            String problem = "the annotations file could not be read: "
                    + annotationFile.getPath() + " — " + parserMessage(e);
            log.error("{} ({})", problem, annotationFile.getAbsolutePath());
            return new Result(new ReportAnnotations(), problem);
        }
    }

    /** Keys a server asserts file may carry beside its block without a word: they describe the file itself. */
    private static final Set<String> SERVER_FILE_OWN_KEYS =
            new HashSet<>(Arrays.asList("$schema", "version", "_comment"));

    private static final String SERVER_SIDE_ONLY =
            "Nothing in it is judged; the client asserts are judged as usual";

    /**
     * The annotations file and the server asserts file ({@code webinsight.report.serverasserts}, spec 005), read into
     * one document: the server file's {@code serverMetrics} block in the place the annotations file's would take, so
     * everything downstream judges the two exactly as one file. A server file states its own load ({@code requiresLoad},
     * C5), so it names nothing in the other file and reads the same alone.
     *
     * <p>Client and server stay apart in what can go wrong (C2): a server file that cannot be used becomes one server
     * problem ({@link ServerMetricsJson#getUnreadable()}, which the mapper refuses as one block problem - SERVER NOT
     * JUDGED, an exit code only under {@code webinsight.report.server.failonerror}) and costs the client asserts
     * nothing; an annotations file that cannot be read costs the server file nothing. With a server file named, a
     * {@code serverMetrics} block left in the annotations file is not read, and a warning names it (perf hub's owner,
     * A29, 2026-12-09): the server side is judged from its own file only, whatever that file is. Spec 005 had refused
     * both rather than choose. Every file is named as it was given, never by a local path it did not give.
     *
     * @param annotationFile    the annotations file, or null when none was configured or detected
     * @param serverAssertsFile the server asserts file, or null for today's one-file read
     */
    public Result read(File annotationFile, File serverAssertsFile) {
        Result client = read(annotationFile);
        if (serverAssertsFile == null) {
            return client;
        }
        ReportAnnotations annotations = client.annotations();
        List<String> warnings = new ArrayList<>(client.warnings());
        ServerFileRead server = new ServerFileRead();
        if (declaresServerAsserts(annotations.getServerMetrics())) {
            server.oldBlock = true;
            String warning = "the annotations file " + (annotationFile == null ? "" : annotationFile.getPath())
                    + " has a serverMetrics block, and the server asserts file " + serverAssertsFile.getPath()
                    + " is given: the block is not read - the server side is judged from "
                    + serverAssertsFile.getPath() + " only. Remove the block from the annotations file";
            log.warn("{}", warning);
            warnings.add(warning);
        }
        annotations.setServerMetrics(serverBlock(serverAssertsFile, warnings, server));
        annotations.recordAssertsFiles(assertsFiles(annotationFile, serverAssertsFile, server));
        return new Result(annotations, client.problem(), warnings);
    }

    /** What reading the server asserts file found that the page needs (1b), beside the block itself. */
    private static final class ServerFileRead {
        /** The file's top-level keys beside its block, verbatim and in order. */
        final Map<String, Object> keys = new LinkedHashMap<>();
        /** True when the file could not be read as one JSON object: the page does not hold what it declares. */
        boolean unreadable;
        /**
         * True when the annotations file declares server asserts too: that block is not read (A29), so the page does
         * not hold it, and saving the annotations file from the page would drop it.
         */
        boolean oldBlock;
    }

    /**
     * The two files as the page names them: bare names only, never a folder (a report names no local path), and why a
     * Download from the page would replace a file with something the page never saw.
     */
    private static AssertsFiles assertsFiles(File annotationFile, File serverAssertsFile, ServerFileRead server) {
        String annotationsName = annotationFile == null ? null : annotationFile.getName();
        String serverName = serverAssertsFile.getName();
        String serverRefusal = null;
        String annotationsRefusal = null;
        if (server.unreadable) {
            serverRefusal = "This run could not read the server asserts file " + serverName + ", so this page does not"
                    + " hold what it declares, and a file saved from here would replace it. Fix " + serverName
                    + " and build the report again.";
        }
        if (server.oldBlock) {
            annotationsRefusal = "The annotations file " + annotationsName + " still holds a serverMetrics block, which"
                    + " this run did not read: the server asserts file " + serverName + " is given. Saving from here"
                    + " would drop that block, so remove the block from the annotations file by hand and build the"
                    + " report again.";
        }
        return new AssertsFiles(annotationsName, serverName, server.keys, serverRefusal, annotationsRefusal);
    }

    /** The server asserts file's block, or a block carrying why it cannot be used. */
    private ServerMetricsJson serverBlock(File file, List<String> warnings, ServerFileRead read) {
        String given = file.getPath();
        if (!file.exists()) {
            return carried(null, "the server asserts file does not exist: " + given + " — nothing in it is judged;"
                    + " the client asserts are judged as usual");
        }
        com.fasterxml.jackson.databind.JsonNode root;
        try {
            log.info("Loading server asserts from: {}", file.getAbsolutePath());
            root = objectMapper.readTree(file);
        } catch (Exception e) {
            read.unreadable = true;
            return carried(null, "the server asserts file could not be read: " + given + " — " + parserMessage(e)
                    + ". " + SERVER_SIDE_ONLY);
        }
        if (!(root instanceof com.fasterxml.jackson.databind.node.ObjectNode)) {
            read.unreadable = true;
            return carried(null, "the server asserts file " + given + " is not a JSON object - it is one object"
                    + " holding a serverMetrics block. " + SERVER_SIDE_ONLY);
        }
        List<String> ignored = new ArrayList<>();
        for (Iterator<String> names = root.fieldNames(); names.hasNext(); ) {
            String name = names.next();
            if (!ServerMetricsMapper.BLOCK_ID.equals(name)) {
                read.keys.put(name, objectMapper.convertValue(root.get(name), Object.class));
            }
            if (!ServerMetricsMapper.BLOCK_ID.equals(name) && !SERVER_FILE_OWN_KEYS.contains(name)) {
                ignored.add(name);
            }
        }
        if (!ignored.isEmpty()) {
            String warning = "the server asserts file " + given + " holds " + String.join(", ", ignored)
                    + " beside serverMetrics: not read - client asserts, notes and markers belong in the annotations"
                    + " file";
            log.warn("{}", warning);
            warnings.add(warning);
        }
        com.fasterxml.jackson.databind.JsonNode block = root.get(ServerMetricsMapper.BLOCK_ID);
        if (block == null || block.isNull()) {
            return carried(null, "the server asserts file " + given + " has no serverMetrics block - it declares"
                    + " nothing, so nothing is judged on the server side; the client asserts are judged as usual");
        }
        try {
            return objectMapper.treeToValue(block, ServerMetricsJson.class);
        } catch (Exception e) {
            return carried(block, "the serverMetrics block in the server asserts file " + given
                    + " could not be read — " + parserMessage(e) + ". " + SERVER_SIDE_ONLY
                    + ". Fix the block's shape (the JSON Schema names every key)");
        }
    }

    /**
     * True when the annotations file's own {@code serverMetrics} block says anything: an absent block and an empty
     * {@code {}} declare nothing, so neither competes with a server asserts file. A block that did not bind declares
     * something (what it holds rides it). The one rule: {@code print-asserts} asks it too, to tell whether a client
     * file alone has a server part (spec 006, iteration 14).
     */
    public boolean declaresServerAsserts(ServerMetricsJson block) {
        if (block == null) {
            return false;
        }
        if (block.getUnreadable() != null) {
            return true;
        }
        com.fasterxml.jackson.databind.JsonNode tree = objectMapper.valueToTree(block);
        for (Iterator<com.fasterxml.jackson.databind.JsonNode> values = tree.elements(); values.hasNext(); ) {
            com.fasterxml.jackson.databind.JsonNode value = values.next();
            if (!value.isNull() && !(value.isContainerNode() && value.size() == 0)) {
                return true;
            }
        }
        return false;
    }

    /**
     * A block that judges nothing and says why: its keys, when it has any, ride verbatim, so a Download still writes
     * what the file said and {@link ServerMetricsJson#publishable()} masks a credential in them by the unbound path's
     * rules.
     */
    private ServerMetricsJson carried(com.fasterxml.jackson.databind.JsonNode block, String why) {
        ServerMetricsJson unreadable = new ServerMetricsJson();
        if (block != null && block.isObject()) {
            Iterator<Map.Entry<String, com.fasterxml.jackson.databind.JsonNode>> fields = block.fields();
            while (fields.hasNext()) {
                Map.Entry<String, com.fasterxml.jackson.databind.JsonNode> f = fields.next();
                unreadable.setUnknownKey(f.getKey(), objectMapper.convertValue(f.getValue(), Object.class));
            }
        }
        unreadable.setUnreadable(why);
        log.warn("{}", why);
        return unreadable;
    }

    /**
     * The file again, without its {@code serverMetrics} block — or null when that does not help:
     * the file is not JSON at all (a syntax error cannot be split, and loses both sides), it has no
     * such block, or the rest of the file does not bind either.
     */
    private Result readWithoutServerBlock(File annotationFile, Exception original) {
        com.fasterxml.jackson.databind.JsonNode root;
        try {
            root = objectMapper.readTree(annotationFile);
        } catch (Exception notJson) {
            return null;
        }
        if (!(root instanceof com.fasterxml.jackson.databind.node.ObjectNode) || !root.has("serverMetrics")) {
            return null;
        }
        com.fasterxml.jackson.databind.node.ObjectNode rest = ((com.fasterxml.jackson.databind.node.ObjectNode) root).deepCopy();
        com.fasterxml.jackson.databind.JsonNode block = rest.remove("serverMetrics");
        ReportAnnotations annotations;
        try {
            annotations = objectMapper.treeToValue(rest, ReportAnnotations.class);
        } catch (Exception clientSideToo) {
            return null;
        }
        ServerMetricsJson unreadable = new ServerMetricsJson();
        if (block != null && block.isObject()) {
            // Verbatim, so a Download from the page writes back what the file said.
            java.util.Iterator<Map.Entry<String, com.fasterxml.jackson.databind.JsonNode>> fields = block.fields();
            while (fields.hasNext()) {
                Map.Entry<String, com.fasterxml.jackson.databind.JsonNode> f = fields.next();
                unreadable.setUnknownKey(f.getKey(), objectMapper.convertValue(f.getValue(), Object.class));
            }
        }
        unreadable.setUnreadable("the serverMetrics block could not be read — " + parserMessage(original)
                + ". Nothing in it is judged; the client asserts are read and judged as usual. "
                + "Fix the block's shape (the JSON Schema names every key)");
        annotations.setServerMetrics(unreadable);
        annotations.migrateLegacyBlocks();
        log.warn("{}: {}", annotationFile.getAbsolutePath(), unreadable.getUnreadable());
        return new Result(annotations, null);
    }

    /** Jackson's own sentence and its line/column, without the source description (a local path). */
    static String parserMessage(Exception e) {
        if (e instanceof com.fasterxml.jackson.core.JsonProcessingException) {
            com.fasterxml.jackson.core.JsonProcessingException j = (com.fasterxml.jackson.core.JsonProcessingException) e;
            String message = j.getOriginalMessage();
            com.fasterxml.jackson.core.JsonLocation at = j.getLocation();
            if (at != null && at.getLineNr() > 0) {
                message += " (line " + at.getLineNr() + ", column " + at.getColumnNr() + ")";
            }
            String path = e instanceof com.fasterxml.jackson.databind.JsonMappingException
                    ? ((com.fasterxml.jackson.databind.JsonMappingException) e).getPathReference() : null;
            if (path != null && !path.isEmpty()) {
                message += " at " + path;
            }
            return message;
        }
        return String.valueOf(e.getMessage());
    }
}
